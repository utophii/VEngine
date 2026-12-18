package com.utophii.config

import com.utophii.api.ColorInterpolation
import com.utophii.api.DisplayOptions
import com.utophii.api.EffectOptions
import com.utophii.api.EffectModifier
import com.utophii.api.FollowDefaults
import com.utophii.api.FollowRotation
import com.utophii.api.ParticleEffect
import com.utophii.api.SurfacePlacement
import com.utophii.effects.PointEffect
import com.utophii.effects.OdeEffect
import com.utophii.effects.OdeCollision
import com.utophii.effects.IterationEffect
import com.utophii.effects.FieldEffect
import com.utophii.effects.FormulaEffect
import com.utophii.math.OdeIntegrator
import com.utophii.effects.AbstractParticleEffect
import com.utophii.effects.CanvasEffect
import com.utophii.effects.DisplayOrientation
import com.utophii.effects.EffectEmitter
import com.utophii.effects.FourierEffect
import com.utophii.effects.ImplicitEffect
import com.utophii.effects.LSystemEffect
import com.utophii.effects.NumericAnimation
import com.utophii.effects.NumericKeyframe
import com.utophii.effects.NumericTrack
import com.utophii.effects.ParamRange
import com.utophii.effects.ParametricEffect
import com.utophii.effects.PointRgb
import com.utophii.effects.ScriptedEffect
import com.utophii.effects.ScriptedLayer
import com.utophii.effects.ShapeEffect
import com.utophii.engine.FXEngine
import com.utophii.engine.PlaceholderExpression
import com.utophii.engine.Placeholders
import com.utophii.math.EasingType
import com.utophii.math.ExpressionEvaluator
import com.utophii.math.ExpressionFunctions
import com.utophii.math.MathUtils
import com.utophii.modifiers.FlockingModifier
import com.utophii.modifiers.MotionModifier
import com.utophii.modifiers.RotationModifier
import com.utophii.modifiers.TurbulenceModifier
import com.utophii.modifiers.VortexModifier
import com.utophii.shapes.FourierSeries
import com.utophii.shapes.ImageShape
import com.utophii.shapes.ObjShape
import com.utophii.shapes.Outlines
import com.utophii.shapes.ShapeException
import com.utophii.shapes.ShapeFiles
import com.utophii.shapes.ShapeVariants
import com.utophii.shapes.SvgShape
import com.utophii.shapes.TextShape
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.entity.Display
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.YAMLException
import java.awt.Shape
import java.io.File
import java.math.BigDecimal
import java.util.logging.Logger

// loads effect descriptions from YAML without recompilation
class YamlEffectLoader internal constructor(
    private val dataFolder: File,
    private val logger: Logger,
    private val primitiveResolver: (String) -> ParticleEffect? = FXEngine::primitiveEffect,
) {
    constructor(plugin: JavaPlugin) : this(plugin.dataFolder, plugin.logger)

    fun validate(): List<EffectValidation> = EffectValidator(dataFolder, FXEngine.externalPrimitives()).validate()

    fun fileNames(): List<String> = EffectFile.discover(effectsDirectory()).map { it.relativePath.substringBeforeLast('.') }

    // Uses the same parsers as loading, with an isolated primitive resolver during validation.
    internal fun parseForValidation(file: EffectFile, raw: Map<String, Any?>): Pair<ParticleEffect, ParticleEffect?>? {
        val functions = parseFunctions(raw[FUNCTIONS_KEY])
        val id = file.id(raw[ID_KEY])
        if (isAtom(raw)) {
            val atom = parseAtom(id, raw, file.relativePath, functions) ?: return null
            if (raw.containsKey(EMITTERS_KEY) || raw.containsKey(THEN_KEY)) {
                logger.warning("Atom emitters/then are ignored. Use a layered effect to spawn other effects.")
            }
            return standaloneAtom(atom, raw, file.relativePath, functions)?.let { it to atom }
        }
        val duration = raw[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS) ?: DEFAULT_DURATION_TICKS
        return loadScripted(id, duration, raw, file, functions)?.let { it to null }
    }

    private val yaml = Yaml(LoaderOptions().apply { setAllowDuplicateKeys(false) })

    // ensures the effects and shapes directories exist
    fun ensureDirectories() {
        effectsDirectory().mkdirs()
        shapesDirectory().mkdirs()
    }

    // loads and registers all YAML effects from plugins/VEngine/effects
    // parametric formula effects are atoms and are registered as primitives (so they can be used as
    // layer bases too); layered scripted effects are registered separately
    //
    // loading runs in two passes: formula atoms are parsed and registered first, because scripted
    // layers resolve their base primitives at parse time and would otherwise race file order
    fun loadAll(): List<ParticleEffect> {
        ensureDirectories()
        FXEngine.clearScripted()
        FXEngine.clearParametricPrimitives()
        Placeholders.resetWarnings()
        PointRgb.resetWarnings()

        val parsedFiles = EffectFile.discover(effectsDirectory()).mapNotNull(::readSource)

        val loaded = mutableListOf<ParticleEffect>()

        // pass 1: register every formula atom so scripted layers can reference them regardless of file names
        parsedFiles.forEach { (file, raw, functions) ->
            if (isAtom(raw)) {
                val effect = parseAtom(file.id(raw[ID_KEY]), raw, file.relativePath, functions) ?: return@forEach
                // played on its own, the atom renders with the particle/color/gradient written next to its block
                val standalone = standaloneAtom(effect, raw, file.relativePath, functions) ?: return@forEach
                if (raw.containsKey(EMITTERS_KEY) || raw.containsKey(THEN_KEY)) {
                    logger.warning(
                        "'${file.relativePath}' is a formula effect. Its emitters/then are ignored. " +
                            "Use it as a layer of a layered effect to spawn other effects.",
                    )
                }
                FXEngine.registerConfigured(effect)
                FXEngine.registerScripted(standalone)
                loaded += effect
            }
        }

        // pass 2: layered scripted effects; all YAML atoms are guaranteed to be resolvable now
        parsedFiles.forEach { (file, raw, functions) ->
            if (!isAtom(raw)) {
                // a duration formula is only known at play time, so layer timing falls back to the default
                val duration = raw[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS)
                    ?: DEFAULT_DURATION_TICKS
                val effect = loadScripted(file.id(raw[ID_KEY]), duration, raw, file, functions) ?: return@forEach
                FXEngine.registerScripted(effect)
                loaded += effect
            }
        }
        return loaded - rejectEmitterProblems(loaded).toSet()
    }

    // warns about emitters pointing at unknown effects and unregisters effects that would spawn themselves forever
    private fun rejectEmitterProblems(loaded: List<ParticleEffect>): List<ParticleEffect> {
        val scripted = loaded.filterIsInstance<ScriptedEffect>()
        scripted.forEach { effect ->
            effect.emittedEffects.filter { FXEngine.effect(it) == null }.distinct().forEach { missing ->
                logger.warning("Effect '${effect.name}' emits unknown effect '$missing'; that emitter will do nothing.")
            }
        }
        val cyclic = EmitterGraph.cyclic(scripted.associate { it.name.lowercase() to it.emittedEffects.map(String::lowercase) })
        val rejected = scripted.filter { it.name.lowercase() in cyclic }
        rejected.forEach { effect ->
            logger.warning("Skipping effect '${effect.name}': its emitters/then spawn it again, directly or through other effects.")
            FXEngine.unregisterScripted(effect.name)
        }
        return rejected
    }

    // loads one YAML effect file into a runtime effect (parametric formula or a layered scripted effect)
    // note: scripted files only resolve layers whose primitives are already registered; bulk loading
    // should use [loadAll], which handles the ordering internally
    fun load(file: File): ParticleEffect? {
        val (source, raw, functions) = readSource(EffectFile.from(effectsDirectory(), file)) ?: return null
        val duration = raw[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS) ?: DEFAULT_DURATION_TICKS
        return if (isAtom(raw)) {
            // the atom's own layer options are checked as when loadAll registers it
            parseAtom(source.id(raw[ID_KEY]), raw, source.relativePath, functions)
                ?.takeIf { atom -> standaloneAtom(atom, raw, source.relativePath, functions) != null }
        } else {
            loadScripted(source.id(raw[ID_KEY]), duration, raw, source, functions)
        }
    }

    private fun readRaw(file: EffectFile): Map<String, Any?>? = try {
        file.diskFile.inputStream().use { stream -> yaml.load<Map<String, Any?>>(stream) }
    } catch (exception: YAMLException) {
        logger.warning("Skipping effect '${file.relativePath}': invalid YAML: ${exception.message}")
        null
    }

    private data class EffectSource(val file: EffectFile, val raw: Map<String, Any?>, val functions: ExpressionFunctions)

    private fun readSource(file: EffectFile): EffectSource? {
        val raw = readRaw(file) ?: return null
        return try {
            EffectSource(file, raw, parseFunctions(raw[FUNCTIONS_KEY]))
        } catch (exception: IllegalArgumentException) {
            logger.warning("Skipping effect '${file.relativePath}': ${exception.message}")
            null
        }
    }

    // wraps an atom into a one-layer effect carrying the file's top-level options, layers of other
    // effects still reference the bare primitive and bring their own options
    private fun standaloneAtom(atom: AbstractParticleEffect, raw: Map<String, Any?>, fileName: String, functions: ExpressionFunctions): ScriptedEffect? {
        val duration = raw[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS) ?: DEFAULT_DURATION_TICKS
        val options = try {
            parseOptions(raw, atom)
        } catch (error: IllegalArgumentException) {
            logger.warning("Skipping effect '$fileName': ${error.message}")
            return null
        }
        val layer = ScriptedLayer(
            effect = atom.name.lowercase(),
            startTick = DEFAULT_START_TICKS,
            // an atom follows the total play duration
            durationTicks = null,
            options = options,
            scaleFormula = parseFormula(raw[SCALE_KEY], SCALE_KEY, fileName, functions),
            parameterFormulas = parseParameterFormulas(raw, fileName, functions),
            inlineEffect = atom,
        )
        return ScriptedEffect(
            atom.name, duration, listOf(layer), atom.followDefaults,
            durationFormula = parseFormula(raw[DURATION_KEY], DURATION_KEY, fileName, functions),
        )
    }

    // builds a formula atom, path is the YAML location of the block in messages, such as "layers[1]."
    private fun parseAtom(id: String, raw: Map<String, Any?>, fileName: String, functions: ExpressionFunctions, path: String = ""): AbstractParticleEffect? {
        val blocks = GEOMETRY_KEYS.count(raw::containsKey)
        if (blocks > 1) {
            logger.warning("Skipping effect '$fileName': use exactly one geometry block per atom or layer.")
            return null
        }
        return when {
            raw.containsKey(CANVAS_KEY) -> parseCanvas(id, raw, fileName, functions, "$path$CANVAS_KEY")
            PROCEDURAL_KEYS.any(raw::containsKey) -> parseProcedural(id, raw, fileName, functions, path)
            raw.containsKey(SDF_KEY) -> parseImplicit(id, raw, fileName, functions)
            raw.containsKey(LSYSTEM_KEY) -> parseLSystem(id, raw, fileName)
            raw.containsKey(SHAPE_KEY) -> parseShape(id, raw, fileName)
            else -> parseParametric(id, raw, fileName, functions, path)
        }
    }

    private fun boolean(block: Map<*, *>, key: String): Boolean {
        val value = block[key] ?: return false
        require(value is Boolean) { "$key must be boolean" }
        return value
    }

    private fun parseCanvas(id: String, raw: Map<String, Any?>, fileName: String, functions: ExpressionFunctions, path: String): CanvasEffect? = try {
        require(EFFECT_KEY !in raw && LAYERS_KEY !in raw) { "'$path' cannot be combined with effect or layers" }
        val block = raw[CANVAS_KEY]
        require(block is Map<*, *>) { "'$path' must be a block" }
        block.keys.forEach { key -> require(key in CANVAS_FIELDS) { "$path.$key is not supported" } }
        val parameters = parseParameters(block[PARAMETERS_KEY])
        if (PARAMETERS_KEY in block) {
            val entries = block[PARAMETERS_KEY]
            require(entries is Map<*, *> && parameters.size == entries.size && parameters.values.all(Double::isFinite)) {
                "$path.$PARAMETERS_KEY must map names to finite numbers"
            }
        }
        fun formula(key: String) = if (key in block) checkedFormula(block[key], "$path.$key", functions) else null
        CanvasEffect(
            name = id,
            rgb = if (RGB_KEY in block) parseRgb(block[RGB_KEY], "$path.$RGB_KEY", functions) else null,
            value = formula(VALUE_KEY),
            alpha = formula(ALPHA_KEY),
            parameters = parameters,
            functions = functions,
            followDefaults = parseFollow(raw[FOLLOW_KEY], fileName),
        )
    } catch (error: IllegalArgumentException) {
        logger.warning("Skipping effect '$fileName': ${error.message}")
        null
    }

    private fun parseProcedural(id: String, raw: Map<String, Any?>, fileName: String, functions: ExpressionFunctions, path: String): AbstractParticleEffect? = try {
        val keys = PROCEDURAL_KEYS.filter(raw::containsKey)
        require(keys.size == 1) { "Expected exactly one procedural generator" }
        val key = keys.single()
        val block = raw[key] as? Map<*, *> ?: error("'$key' must be a block")
        checkProceduralOrientation(key, block, "$path$key", functions)
        fun formula(name: String, default: String): String = block[name]?.toString() ?: default
        fun formulas(value: Any?, label: String): Map<String, String> {
            require(value is Map<*, *> && value.isNotEmpty()) { "'$label' must be a nonempty formula map" }
            return value.entries.associate { (k, v) ->
                require(k is String && (v is String || v is Number)) { "Invalid '$label' entry" }
                k to v.toString()
            }
        }
        val parameters = parseParameters(block[PARAMETERS_KEY])
        val follow = parseFollow(raw[FOLLOW_KEY], fileName)
        val rgb = proceduralRgb(key, block, "$path$key", functions)
        val output = block["output"]?.let { value -> formulas((value as? Map<*, *>)?.filterKeys { it != RGB_KEY } ?: value, "output") }
        when (key) {
            "points" -> PointEffect(id, formula("samples", "128"), output ?: error("points requires output"), parameters, functions, follow, rgb)
            "ode" -> OdeEffect(
                id, formulas(block["initial"], "initial"), formulas(block["derivatives"], "derivatives"),
                OdeIntegrator.Method.valueOf(formula("method", "rk4").uppercase()),
                formula("step", "0.01"), formula("samples", "256"),
                boolean(block, "includeInitial"),
                formula("reveal", "1"), output ?: FormulaEffect.XYZ, parameters, functions, follow,
                collision = parseOdeCollision(block["collision"]),
            )
            "iteration" -> {
                val branches = block["branches"] as? List<*> ?: error("iteration requires branches")
                IterationEffect(
                    id, formulas(block["initial"], "initial"), branches.map { formulas(it, "branches") },
                    IterationEffect.Selection.valueOf(formula("selection", "hash").uppercase()),
                    boolean(block, "reverse"),
                    formula("iterations", "24"), formula("samples", "512"), formula("copies", "1"),
                    output ?: FormulaEffect.XYZ, parameters, functions, follow,
                )
            }
            else -> FieldEffect(
                id, block["f"]?.toString() ?: error("field requires f"),
                FieldEffect.Domain.valueOf(formula("domain", "square").uppercase()),
                formula("samples", "256"), formula("peak", "1"), formula("settle", "60"),
                formula("period", "0"), formula("jitter", "0"),
                output ?: mapOf("x" to "u", "y" to "0", "z" to "v", "value" to "strength"),
                parameters, functions, follow,
            )
        }
    } catch (error: RuntimeException) {
        logger.warning("Skipping procedural effect '$fileName': ${error.message}")
        null
    }

    private fun parseOdeCollision(value: Any?): OdeCollision {
        if (value == null) return OdeCollision()
        require(value is Map<*, *>) { "collision must be a block" }
        require(value.keys.all { it in setOf("response", "restitution", "substeps", "maxBounces") }) { "Unknown collision setting" }
        fun number(key: String, default: Double): Double {
            if (!value.containsKey(key)) return default
            return requireNotNull(value[key]?.toString()?.toDoubleOrNull()) { "collision.$key must be numeric" }
        }
        fun integer(key: String, default: Int): Int {
            val number = number(key, default.toDouble())
            require(number.isFinite() && number == number.toInt().toDouble()) { "collision.$key must be an integer" }
            return number.toInt()
        }
        return OdeCollision(
            response = OdeCollision.Response.valueOf((value["response"]?.toString() ?: "none").uppercase()),
            restitution = number("restitution", 1.0),
            substeps = integer("substeps", 1),
            maxBounces = integer("maxBounces", 8),
        )
    }

    // builds an implicit surface effect from an sdf YAML block
    private fun parseImplicit(id: String, raw: Map<String, Any?>, fileName: String, functions: ExpressionFunctions): ImplicitEffect? {
        val block = raw[SDF_KEY] as? Map<*, *> ?: run {
            logger.warning("Skipping sdf effect '$fileName': 'sdf' must be a block with an 'f' formula.")
            return null
        }
        val formula = block[F_KEY]?.toString()?.takeIf(String::isNotBlank) ?: run {
            logger.warning("Skipping sdf effect '$fileName': missing 'f' formula.")
            return null
        }
        val value = block[VALUE_KEY]?.toString()?.takeIf(String::isNotBlank)
        if (!validateFormulas(listOfNotNull(formula, value), fileName, functions)) return null
        return ImplicitEffect(
            name = id,
            formula = formula,
            valueFormula = value,
            bounds = block[BOUNDS_KEY]?.number()?.takeIf { it > 0.0 } ?: DEFAULT_SDF_BOUNDS,
            defaultPoints = block[POINTS_KEY]?.number()?.toInt() ?: DEFAULT_SDF_POINTS,
            defaults = parseParameters(block[PARAMETERS_KEY]),
            angularSpeed = block[ANGULAR_SPEED_KEY]?.number() ?: DEFAULT_ANGULAR_SPEED,
            followDefaults = parseFollow(raw[FOLLOW_KEY], fileName),
            functions = functions,
        )
    }

    // builds a turtle-drawn L-system from an lsystem YAML block
    private fun parseLSystem(id: String, raw: Map<String, Any?>, fileName: String): LSystemEffect? {
        val block = raw[LSYSTEM_KEY] as? Map<*, *> ?: run {
            logger.warning("Skipping lsystem effect '$fileName': 'lsystem' must be a block with 'axiom' and 'rules'.")
            return null
        }
        val axiom = block[AXIOM_KEY]?.toString()?.takeIf(String::isNotBlank) ?: run {
            logger.warning("Skipping lsystem effect '$fileName': missing 'axiom'.")
            return null
        }
        // rules: one symbol -> its replacement, or a list of replacements picked at random
        val rules = (block[RULES_KEY] as? Map<*, *>).orEmpty().mapNotNull { (symbol, replacement) ->
            val key = symbol?.toString()
            val productions = parseProductions(replacement, fileName, symbol)
            if (key == null || key.length != 1 || productions.isNullOrEmpty()) {
                logger.warning(
                    "In '$fileName': ignoring lsystem rule '$symbol' " +
                        "(a rule maps one symbol to a string or to a list of strings / { to, weight } entries).",
                )
                return@mapNotNull null
            }
            key[0] to productions
        }.toMap()
        val iterations = block[ITERATIONS_KEY]?.number()?.toInt()?.coerceAtLeast(0) ?: DEFAULT_LSYSTEM_ITERATIONS
        val anchor = block[ANCHOR_KEY]?.toString()?.lowercase()
        if (anchor != null && anchor != ANCHOR_BASE && anchor != ANCHOR_CENTER) {
            logger.warning("In '$fileName': unknown lsystem anchor '$anchor'; expected '$ANCHOR_BASE' or '$ANCHOR_CENTER'.")
        }
        val effect = LSystemEffect(
            name = id,
            axiom = axiom.filterNot(Char::isWhitespace),
            rules = rules,
            iterations = iterations,
            angleDegrees = block[ANGLE_KEY]?.number() ?: DEFAULT_LSYSTEM_ANGLE,
            size = block[SIZE_KEY]?.number()?.takeIf { it > 0.0 } ?: DEFAULT_LSYSTEM_SIZE,
            spacing = block[SPACING_KEY]?.number()?.takeIf { it > 0.0 } ?: DEFAULT_LSYSTEM_SPACING,
            maxPoints = block[POINTS_KEY]?.number()?.toInt()?.coerceIn(1, MAX_LSYSTEM_POINTS) ?: DEFAULT_LSYSTEM_POINTS,
            growthTicks = block[GROWTH_KEY]?.number()?.coerceAtLeast(0.0) ?: 0.0,
            anchorCenter = anchor == ANCHOR_CENTER,
            angularSpeed = block[ANGULAR_SPEED_KEY]?.number() ?: DEFAULT_ANGULAR_SPEED,
            followDefaults = parseFollow(raw[FOLLOW_KEY], fileName),
            seed = block[SEED_KEY]?.number()?.toLong(),
        )
        if (effect.appliedIterations < iterations) {
            logger.warning(
                "In '$fileName': lsystem stopped after ${effect.appliedIterations} of $iterations iterations " +
                    "(more than ${LSystemEffect.MAX_SYMBOLS} symbols).",
            )
        }
        return effect
    }

    // builds an imported shape from a shape YAML block: exactly one of image, text, obj or svg
    private fun parseShape(id: String, raw: Map<String, Any?>, fileName: String): AbstractParticleEffect? {
        val block = raw[SHAPE_KEY] as? Map<*, *> ?: run {
            logger.warning("Skipping shape effect '$fileName': 'shape' must be a block with an image, text, obj or svg source.")
            return null
        }
        val sources = SHAPE_SOURCES.filter(block::containsKey)
        if (sources.size != 1) {
            logger.warning("Skipping shape effect '$fileName': 'shape' needs exactly one of ${SHAPE_SOURCES.joinToString()}.")
            return null
        }
        val anchor = block[ANCHOR_KEY]?.toString()?.lowercase()
        if (anchor != null && anchor != ANCHOR_BASE && anchor != ANCHOR_CENTER) {
            logger.warning("In '$fileName': unknown shape anchor '$anchor'; expected '$ANCHOR_BASE' or '$ANCHOR_CENTER'.")
        }
        val settings = ShapeSettings(
            size = block[SIZE_KEY].number()?.takeIf { it > 0.0 } ?: DEFAULT_SHAPE_SIZE,
            points = block[POINTS_KEY].number()?.toInt()?.coerceIn(1, MAX_SHAPE_POINTS) ?: DEFAULT_SHAPE_POINTS,
            anchorBase = anchor == ANCHOR_BASE,
            growth = block[GROWTH_KEY].number()?.coerceAtLeast(0.0) ?: 0.0,
            angularSpeed = block[ANGULAR_SPEED_KEY].number() ?: 0.0,
            mode = block[MODE_KEY]?.toString()?.trim()?.lowercase(),
        )
        val source = sources.single()
        return try {
            when (source) {
                IMAGE_KEY -> parseImageShape(id, block, settings, raw, fileName)
                OBJ_KEY -> parseObjShape(id, block, settings, raw, fileName)
                SVG_KEY -> {
                    val path = SvgShape.load(ShapeFiles.resolve(shapesDirectory(), block[SVG_KEY].toString()))
                    parseOutlineShape(id, block, settings, raw, fileName, template = null) { path }
                }
                else -> {
                    val text = block[TEXT_KEY]?.toString()?.takeIf(String::isNotBlank)
                        ?: throw ShapeException("'text' is empty")
                    val glyphs = TextShape(TextShape.font(block[FONT_KEY]?.toString(), block[STYLE_KEY]?.toString(), shapesDirectory()))
                    parseOutlineShape(id, block, settings, raw, fileName, template = text, glyphs::outline)
                }
            }
        } catch (error: ShapeException) {
            logger.warning("Skipping shape effect '$fileName': ${error.message}.")
            null
        } catch (error: Exception) {
            logger.warning("Skipping shape effect '$fileName': $error")
            null
        } catch (error: LinkageError) {
            // AWT font support missing on a headless server
            logger.warning("Skipping shape effect '$fileName': $error")
            null
        }
    }

    private fun parseImageShape(id: String, block: Map<*, *>, settings: ShapeSettings, raw: Map<String, Any?>, fileName: String): ShapeEffect {
        val colors = block[COLORS_KEY]?.toString()?.lowercase() ?: COLORS_IMAGE
        if (colors != COLORS_IMAGE && colors != COLORS_GRADIENT) {
            logger.warning("In '$fileName': unknown shape colors '$colors'; expected '$COLORS_IMAGE' or '$COLORS_GRADIENT'.")
        }
        val cloud = ImageShape.load(
            ShapeFiles.resolve(shapesDirectory(), block[IMAGE_KEY].toString()),
            settings.points,
            alpha = block[ALPHA_KEY].number() ?: DEFAULT_IMAGE_ALPHA,
            background = parseColor(block[BACKGROUND_KEY])?.asRGB(),
            tolerance = block[TOLERANCE_KEY].number() ?: DEFAULT_IMAGE_TOLERANCE,
        )
        return ShapeEffect(
            id, ShapeVariants.fixed(cloud.fitted(settings.size, settings.anchorBase)), settings.growth, settings.angularSpeed,
            sourceColors = colors != COLORS_GRADIENT, followDefaults = parseFollow(raw[FOLLOW_KEY], fileName),
        )
    }

    private fun parseObjShape(id: String, block: Map<*, *>, settings: ShapeSettings, raw: Map<String, Any?>, fileName: String): ShapeEffect {
        val mode = ObjShape.Mode.entries.firstOrNull { it.name.equals(settings.mode ?: OBJ_DEFAULT_MODE, ignoreCase = true) } ?: run {
            logger.warning("In '$fileName': unknown obj mode '${settings.mode}'; expected vertices, edges or surface.")
            ObjShape.Mode.SURFACE
        }
        val cloud = ObjShape.load(ShapeFiles.resolve(shapesDirectory(), block[OBJ_KEY].toString())).cloud(mode, settings.points)
        return ShapeEffect(
            id, ShapeVariants.fixed(cloud.fitted(settings.size, settings.anchorBase)), settings.growth, settings.angularSpeed,
            sourceColors = false, followDefaults = parseFollow(raw[FOLLOW_KEY], fileName),
        )
    }

    // svg and text: an outline traced by particles, filled with them, or drawn by epicycles
    // template is the text with placeholders
    private fun parseOutlineShape(
        id: String,
        block: Map<*, *>,
        settings: ShapeSettings,
        raw: Map<String, Any?>,
        fileName: String,
        template: String?,
        outline: (String) -> Shape,
    ): AbstractParticleEffect {
        val follow = parseFollow(raw[FOLLOW_KEY], fileName)
        val contours = { text: String -> Outlines.contours(outline(text)) }
        fun <T : Any> variants(build: (String) -> T): ShapeVariants<T> =
            if (template == null) ShapeVariants.fixed(build("")) else ShapeVariants.text(template, build)

        return when (settings.mode ?: MODE_OUTLINE) {
            MODE_FOURIER -> {
                val samples = block[SAMPLES_KEY].number()?.toInt()?.coerceIn(MIN_FOURIER_SAMPLES, MAX_FOURIER_SAMPLES)
                    ?: DEFAULT_FOURIER_SAMPLES
                val series = variants { text -> FourierSeries.of(Outlines.fitted(contours(text), settings.size, settings.anchorBase), samples) }
                FourierEffect(
                    name = id,
                    series = series,
                    defaultEpicycles = block[EPICYCLES_KEY].number()?.toInt()?.coerceAtLeast(1) ?: DEFAULT_EPICYCLES,
                    periodTicks = block[PERIOD_KEY].number()?.coerceAtLeast(1.0) ?: DEFAULT_FOURIER_PERIOD,
                    trail = block[TRAIL_KEY].number()?.coerceIn(0.0, 1.0) ?: 1.0,
                    spacing = block[SPACING_KEY].number()?.takeIf { it > 0.0 } ?: DEFAULT_FOURIER_SPACING,
                    angularSpeed = settings.angularSpeed,
                    followDefaults = follow,
                )
            }
            MODE_FILL -> {
                val evenOdd = block[FILL_RULE_KEY]?.toString()?.lowercase() == FILL_RULE_EVEN_ODD
                val shape = variants { text ->
                    Outlines.fill(Outlines.path(outline(text), evenOdd), settings.points).fitted(settings.size, settings.anchorBase)
                }
                ShapeEffect(id, shape, settings.growth, settings.angularSpeed, sourceColors = false, followDefaults = follow)
            }
            else -> {
                if (settings.mode != MODE_OUTLINE) {
                    logger.warning("In '$fileName': unknown shape mode '${settings.mode}'; expected outline, fill or fourier.")
                }
                val shape = variants { text -> Outlines.outline(contours(text), settings.points).fitted(settings.size, settings.anchorBase) }
                ShapeEffect(id, shape, settings.growth, settings.angularSpeed, sourceColors = false, followDefaults = follow)
            }
        }
    }

    // options every shape source shares
    private class ShapeSettings(
        val size: Double,
        val points: Int,
        val anchorBase: Boolean,
        val growth: Double,
        val angularSpeed: Double,
        val mode: String?,
    )

    // "F[+F]F" is one production, ["F[+F]F", "F[-F]F"] are equally likely; [{ to: "F[+F]F", weight: 2 }, ...] are weighted
    private fun parseProductions(value: Any?, fileName: String, symbol: Any?): List<LSystemEffect.Production>? = when (value) {
        null -> null
        is List<*> -> value.mapNotNull { entry ->
            when (entry) {
                is Map<*, *> -> {
                    val successor = entry[TO_KEY]?.toString()
                    val weight = entry[WEIGHT_KEY]?.number() ?: DEFAULT_PRODUCTION_WEIGHT
                    if (successor == null || weight <= 0.0) {
                        logger.warning("In '$fileName': ignoring a production of lsystem rule '$symbol' (needs 'to' and a positive 'weight').")
                        null
                    } else {
                        LSystemEffect.Production(successor.filterNot(Char::isWhitespace), weight)
                    }
                }
                null -> null
                else -> LSystemEffect.Production(entry.toString().filterNot(Char::isWhitespace))
            }
        }
        is Map<*, *> -> null
        else -> listOf(LSystemEffect.Production(value.toString().filterNot(Char::isWhitespace)))
    }

    // builds a parametric formula effect from a `curve`/`surface` YAML block
    private fun parseParametric(id: String, raw: Map<String, Any?>, fileName: String, functions: ExpressionFunctions, path: String): ParametricEffect? {
        val blockKey = curveOrSurfaceKey(raw)
        val block = (raw[blockKey] as? Map<*, *>) ?: run {
            logger.warning("Skipping parametric effect '${fileName}': missing 'curve' or 'surface' block.")
            return null
        }
        val variables = parseStringList(block[VARIABLES_KEY], defaultVariables(raw))
        val sampling = parseIntList(block[SAMPLES_KEY] ?: block[SAMPLES_X_KEY], if (variables.size > 1) DEFAULT_SURFACE_SAMPLES else DEFAULT_CURVE_SAMPLES)
            .let { sampleList ->
                if (variables.size > 1 && sampleList.size < 2) {
                    listOf(sampleList.firstOrNull() ?: DEFAULT_SURFACE_SAMPLES[0], sampleList.getOrElse(1) { DEFAULT_SURFACE_SAMPLES[1] })
                } else sampleList
            }
        val ranges = parseRanges(block[RANGE_KEY], variables.size)
        val x = block[X_KEY]?.toString()?.takeIf(String::isNotBlank) ?: DEFAULT_FORMULA_X
        val y = block[Y_KEY]?.toString()?.takeIf(String::isNotBlank) ?: DEFAULT_FORMULA_Y
        val z = block[Z_KEY]?.toString()?.takeIf(String::isNotBlank) ?: DEFAULT_FORMULA_Z
        val defaults = parseParameters(block[PARAMETERS_KEY])
        val angularSpeed = block[ANGULAR_SPEED_KEY]?.number() ?: DEFAULT_ANGULAR_SPEED
        val value = block[VALUE_KEY]?.toString()?.takeIf(String::isNotBlank)
        val age = block[AGE_KEY]?.toString()?.takeIf(String::isNotBlank)

        // fail fast on a malformed formula so the user sees a clear message instead of a silent no-op
        if (!validateFormulas(listOfNotNull(x, y, z, value, age), fileName, functions)) return null
        val (orientation, rgb) = try {
            parseParametricOrientation(block, blockKey, "$path$blockKey", variables.size, functions) to
                block[RGB_KEY]?.let { parseRgb(it, "$path$blockKey.$RGB_KEY", functions) }
        } catch (error: IllegalArgumentException) {
            logger.warning("Skipping effect '$fileName': ${error.message}")
            return null
        }
        return ParametricEffect(
            name = id,
            variables = variables,
            sampling = sampling,
            ranges = ranges,
            xFormula = x,
            yFormula = y,
            zFormula = z,
            defaults = defaults,
            angularSpeed = angularSpeed,
            followDefaults = parseFollow(raw[FOLLOW_KEY], fileName),
            valueFormula = value,
            functions = functions,
            ageFormula = age,
            orientation = orientation,
            rgb = rgb,
        )
    }

    // rgb of a points block lives next to its coordinates in output
    private fun proceduralRgb(key: String, block: Map<*, *>, blockPath: String, functions: ExpressionFunctions): PointRgb? {
        require(!block.containsKey(RGB_KEY)) {
            if (key == POINTS_KEY) "$blockPath.$RGB_KEY is not supported, the per-point color belongs in $blockPath.output.$RGB_KEY"
            else "$blockPath.$RGB_KEY is not supported, only curve, surface, canvas and points.output set a per-point color"
        }
        val output = block["output"] as? Map<*, *> ?: return null
        val value = output[RGB_KEY] ?: return null
        require(key == POINTS_KEY) {
            "$blockPath.output.$RGB_KEY is not supported, only curve, surface, canvas and points.output set a per-point color"
        }
        return parseRgb(value, "$blockPath.output.$RGB_KEY", functions)
    }

    // r, g and b formulas with one shared range, path names the block in messages
    private fun parseRgb(value: Any?, path: String, functions: ExpressionFunctions): PointRgb {
        require(value is Map<*, *>) { "$path must be a block with r, g and b, found '$value'" }
        value.keys.firstOrNull { it !in RGB_FIELDS }?.let { key ->
            throw IllegalArgumentException("$path.$key is not supported, expected r, g, b and range")
        }
        val channels = PointRgb.CHANNEL_NAMES.map { channel ->
            require(value.containsKey(channel)) { "$path.$channel is required, rgb needs all of r, g and b" }
            checkedFormula(value[channel], "$path.$channel", functions)
        }
        val range = when (val raw = value[RANGE_KEY]) {
            null -> PointRgb.Range.UNIT
            else -> PointRgb.Range.entries.firstOrNull { raw is String && it.name.equals(raw.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("$path.$RANGE_KEY must be unit or byte, found '$raw'")
        }
        return PointRgb(channels[0], channels[1], channels[2], range)
    }

    // normal*, rot* or alignToNormal of a curve or surface block, blockPath names it in messages
    private fun parseParametricOrientation(
        block: Map<*, *>,
        blockKey: String,
        blockPath: String,
        variableCount: Int,
        functions: ExpressionFunctions,
    ): DisplayOrientation? {
        val explicit = DisplayOrientation.fromFields(orientationFormulas(block, blockPath, functions), blockPath)
        if (!block.containsKey(DisplayOrientation.ALIGN_KEY)) {
            return explicit
        }
        val alignPath = "$blockPath.${DisplayOrientation.ALIGN_KEY}"
        require(blockKey == SURFACE_KEY) {
            "$alignPath is not supported. Automatic normals need a surface block with two variables, " +
                "a curve sets normalX/normalY/normalZ or rotX/rotY/rotZ"
        }
        require(variableCount == 2) { "$alignPath needs exactly two surface variables, found $variableCount" }
        require(explicit == null) {
            DisplayOrientation.conflict(blockPath, DisplayOrientation.FORMULA_KEYS.filter(block::containsKey) + DisplayOrientation.ALIGN_KEY)
        }
        val mode = block[DisplayOrientation.ALIGN_KEY]
        val side = DisplayOrientation.Side.entries.firstOrNull { mode is String && it.name.equals(mode.trim(), ignoreCase = true) }
        return DisplayOrientation.AlignToNormal(side ?: throw IllegalArgumentException("$alignPath must be outward or inward, found '$mode'"))
    }

    private fun checkedFormula(value: Any?, path: String, functions: ExpressionFunctions): String {
        val formula = when (value) {
            is Number -> value.takeIf { it.toDouble().isFinite() }?.let { BigDecimal(it.toString()).toPlainString() }
            is String -> value.takeIf(String::isNotBlank)
            else -> null
        } ?: throw IllegalArgumentException("$path must be a number or a nonempty formula, found '$value'")
        try {
            ExpressionEvaluator.compileOrThrow(formula, functions)
        } catch (error: RuntimeException) {
            throw IllegalArgumentException("$path has an invalid formula '$formula': ${error.message}")
        }
        return formula
    }

    // normal and rot fields of a block as compile-checked formula strings
    private fun orientationFormulas(block: Map<*, *>, blockPath: String, functions: ExpressionFunctions): Map<String, String> =
        DisplayOrientation.FORMULA_KEYS.filter(block::containsKey).associateWith { key ->
            checkedFormula(block[key], "$blockPath.$key", functions)
        }

    // points accepts normal and rot outputs, other generators and automatic normals are rejected with their path
    private fun checkProceduralOrientation(key: String, block: Map<*, *>, blockPath: String, functions: ExpressionFunctions) {
        require(!block.containsKey(DisplayOrientation.ALIGN_KEY)) {
            "$blockPath.${DisplayOrientation.ALIGN_KEY} is not supported. Automatic normals need a surface block, " +
                "$blockPath.output sets normalX/normalY/normalZ or rotX/rotY/rotZ"
        }
        val output = block["output"] as? Map<*, *> ?: return
        val outputPath = "$blockPath.output"
        if (key != POINTS_KEY) {
            DisplayOrientation.FORMULA_KEYS.firstOrNull(output::containsKey)?.let { field ->
                throw IllegalArgumentException("$outputPath.$field is not supported, only points.output sets an orientation")
            }
            return
        }
        DisplayOrientation.fromFields(orientationFormulas(output, outputPath, functions), outputPath)
    }

    // builds a layered scripted effect from `layers` or a legacy single layer
    private fun loadScripted(id: String, duration: Long, raw: Map<String, Any?>, file: EffectFile, functions: ExpressionFunctions): ScriptedEffect? {
        val placement = try {
            if (raw.containsKey(SURFACE_PLACEMENT_KEY)) parseSurfacePlacement(raw[SURFACE_PLACEMENT_KEY], SURFACE_PLACEMENT_KEY) else null
        } catch (error: IllegalArgumentException) {
            logger.warning("Skipping effect '${file.relativePath}': ${error.message}")
            return null
        }
        val layers = parseLayers(raw, duration, file, functions)
        if (layers.isEmpty()) {
            logger.warning("Skipping effect '${file.relativePath}': no valid layers were found.")
            return null
        }
        val emitters = parseEmitters(raw[EMITTERS_KEY], fromEnd = false, file) +
            parseEmitters(raw[THEN_KEY], fromEnd = true, file)
        val durationFormula = parseFormula(raw[DURATION_KEY], DURATION_KEY, file.relativePath, functions)
        return ScriptedEffect(id, duration, withFileOptions(layers, raw, placement), parseFollow(raw[FOLLOW_KEY], file.relativePath), emitters, durationFormula)
    }

    // File options apply to every layer, an explicit layer placement overrides the file default.
    private fun withFileOptions(layers: List<ScriptedLayer>, raw: Map<String, Any?>, placement: SurfacePlacement?): List<ScriptedLayer> {
        val exempt = parseBudgetExempt(raw[BUDGET_KEY]) == true
        val lodOff = raw[LOD_KEY] == false
        if (!exempt && !lodOff && placement == null) {
            return layers
        }
        return layers.map { layer ->
            val builder = layer.options.toBuilder()
            if (exempt) builder.budgetExempt(true)
            if (lodOff) builder.lod(false)
            if (layer.options.surfacePlacement == null) builder.surfacePlacement(placement)
            layer.copy(options = builder.build())
        }
    }

    // budget: exempt keeps an effect out of the particle limits and the lag-driven quality drop
    private fun parseBudgetExempt(value: Any?): Boolean? {
        val mode = value?.toString()?.trim()?.lowercase() ?: return null
        return when (mode) {
            BUDGET_EXEMPT -> true
            BUDGET_NORMAL -> false
            else -> {
                logger.warning("Unknown budget '$value' in VEngine YAML; expected '$BUDGET_EXEMPT' or '$BUDGET_NORMAL'.")
                null
            }
        }
    }

    // parses emitters: or then:
    private fun parseEmitters(value: Any?, fromEnd: Boolean, file: EffectFile): List<EffectEmitter> {
        val entries = when (value) {
            null -> return emptyList()
            is List<*> -> value
            else -> listOf(value)
        }
        return entries.mapNotNull { entry ->
            val node = entry as? Map<*, *> ?: mapOf(EFFECT_KEY to entry)
            val effect = node[EFFECT_KEY]?.toString()?.trim()?.lowercase()?.takeIf(String::isNotBlank) ?: run {
                logger.warning("Skipping an ${if (fromEnd) THEN_KEY else EMITTERS_KEY} entry without 'effect' in '${file.relativePath}'.")
                return@mapNotNull null
            }
            val every = node[EVERY_KEY].number()?.toLong()?.takeIf { it > 0L }
            val count = node[COUNT_KEY].number()?.toInt()?.coerceAtLeast(1)
            EffectEmitter(
                effect = file.reference(effect),
                startTick = (node[if (fromEnd) DELAY_KEY else START_KEY].number()?.toLong() ?: DEFAULT_START_TICKS)
                    .coerceAtLeast(MIN_START_TICKS),
                // `count` alone repeats every tick
                every = every ?: count?.takeIf { it > 1 }?.let { 1L },
                count = count,
                offset = parseOffset(node[OFFSET_KEY])?.let { (x, y, z) -> Vector(x, y, z) },
                scale = node[SCALE_KEY].number()?.takeIf { it > 0.0 } ?: 1.0,
                duration = node[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS),
                fromEnd = fromEnd,
            )
        }
    }

    // an effect with this block follows whoever plays it
    private fun parseFollow(value: Any?, fileName: String): FollowDefaults? {
        if (value == true) {
            return FollowDefaults()
        }
        val node = value as? Map<*, *> ?: return null
        val offset = parseOffset(node[OFFSET_KEY])?.let { (x, y, z) -> Vector(x, y, z) }
        val rotationName = node[ROTATION_KEY]?.toString()?.trim()
        val rotation = rotationName?.let { name ->
            FollowRotation.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: run {
                    logger.warning(
                        "Unknown follow rotation '$name' in '$fileName'; expected one of " +
                            FollowRotation.entries.joinToString { it.name.lowercase() } + ".",
                    )
                    null
                }
        }
        val stopWithEntity = node[STOP_WITH_ENTITY_KEY] as? Boolean
        return FollowDefaults(offset, rotation, stopWithEntity)
    }

    // formula atoms
    internal fun isAtom(raw: Map<String, Any?>): Boolean {
        val type = raw[TYPE_KEY]?.toString()?.lowercase()
        return GEOMETRY_KEYS.any(raw::containsKey) || type in PARAMETRIC_TYPES
    }

    private fun curveOrSurfaceKey(raw: Map<String, Any?>): String {
        return if (raw.containsKey(SURFACE_KEY)) SURFACE_KEY else CURVE_KEY
    }

    private fun defaultVariables(raw: Map<String, Any?>): List<String> {
        // a surface block implies two variables; a curve block implies one
        return if (raw.containsKey(SURFACE_KEY)) DEFAULT_SURFACE_VARIABLES else DEFAULT_CURVE_VARIABLES
    }

    private fun parseStringList(value: Any?, fallback: List<String>): List<String> {
        val list = value as? List<*> ?: return fallback
        val parsed = list.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
        return parsed.ifEmpty { fallback }
    }

    private fun parseIntList(value: Any?, fallback: List<Int>): List<Int> {
        // a scalar `samples: 100` applies to the first (and only) sampling dimension
        val scalar = value?.number()
        if (scalar != null) {
            return listOf(scalar.toInt().coerceAtLeast(MIN_SAMPLES))
        }
        val list = value as? List<*> ?: return listOf(fallback.firstOrNull() ?: MIN_SAMPLES)
        val parsed = list.mapNotNull { it.number()?.toInt()?.coerceAtLeast(MIN_SAMPLES) }
        return parsed.ifEmpty { listOf(fallback.firstOrNull() ?: MIN_SAMPLES) }
    }

    private fun parseRanges(value: Any?, variableCount: Int): List<ParamRange> {
        val ranges = if (value is List<*>) {
            value.mapNotNull { rangeNode ->
                val range = (rangeNode as? Map<*, *>) ?: return@mapNotNull null
                val first = range[MIN_KEY].number() ?: return@mapNotNull null
                val last = range[MAX_KEY].number() ?: return@mapNotNull null
                ParamRange(first, last)
            }
        } else {
            emptyList()
        }
        return if (ranges.size >= variableCount) ranges.take(variableCount)
        else (ranges + List(variableCount - ranges.size) { DEFAULT_RANGE }).take(variableCount)
    }

    private fun parseLayers(raw: Map<String, Any?>, effectDuration: Long, file: EffectFile, functions: ExpressionFunctions): List<ScriptedLayer> {
        val configuredLayers = raw[LAYERS_KEY]
        if (configuredLayers is List<*>) {
            // positions in the original list name layers in messages, entries that are not blocks keep their index
            val indexed = configuredLayers.withIndex().mapNotNull { (index, node) -> (node as? Map<*, *>)?.let { index to it } }
            val nodes = indexed.map { it.second }
            val timeline = LayerTimeline.resolve(nodes.map(::parseTiming), effectDuration)
            timeline.problems.forEach { problem -> logger.warning("In '${file.relativePath}': $problem.") }
            return indexed.zip(timeline.starts).mapNotNull { (entry, start) ->
                start?.let { parseLayer(entry.second, it, file, functions, "$LAYERS_KEY[${entry.first}].") }
            }
        }

        // backward-compatible single-layer format
        val legacyLayer = parseLayer(raw, parseTiming(raw).start, file, functions)
        return legacyLayer?.let(::listOf) ?: emptyList()
    }

    private fun parseTiming(raw: Map<*, *>): LayerTimeline.Timing = LayerTimeline.Timing(
        id = raw[ID_KEY]?.toString()?.takeIf(String::isNotBlank),
        start = raw[START_KEY].number()?.toLong()?.coerceAtLeast(MIN_START_TICKS) ?: DEFAULT_START_TICKS,
        duration = raw[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS),
        after = raw[AFTER_KEY]?.toString()?.takeIf(String::isNotBlank),
        delay = raw[DELAY_KEY].number()?.toLong()?.coerceAtLeast(MIN_START_TICKS) ?: DEFAULT_START_TICKS,
    )

    private fun parseLayer(raw: Map<*, *>, startTick: Long, file: EffectFile, functions: ExpressionFunctions, path: String = ""): ScriptedLayer? {
        val atomSource = raw.entries.associate { it.key.toString() to it.value }
        val embedded = isAtom(atomSource)
        if (embedded && raw.containsKey(EFFECT_KEY)) {
            logger.warning("In '${file.relativePath}': a layer must use either 'effect' or inline geometry.")
            return null
        }
        val inline = if (embedded) parseAtom("${file.relativePath}:${raw[ID_KEY] ?: startTick}", atomSource, file.relativePath, functions, path) ?: return null else null
        val effectName = inline?.name ?: raw[EFFECT_KEY]?.toString()?.lowercase()?.takeIf(String::isNotBlank)?.let(file::reference) ?: return null
        val primitive = inline ?: primitiveResolver(effectName)
        if (primitive == null) {
            logger.warning("Skipping layer for unknown primitive effect '$effectName'.")
            return null
        }

        val durationTicks = raw[DURATION_KEY].number()?.toLong()?.coerceAtLeast(MIN_DURATION_TICKS)
        val options = try {
            parseOptions(raw, primitive, path)
        } catch (error: IllegalArgumentException) {
            val skipped = if (path.isEmpty()) "effect" else "layer ${path.removeSuffix(".")} of"
            logger.warning("Skipping $skipped '${file.relativePath}': ${error.message}")
            return null
        }
        val animation = parseAnimation(raw[ANIMATION_KEY])

        return ScriptedLayer(
            effect = effectName,
            startTick = startTick,
            durationTicks = durationTicks,
            options = options,
            animation = animation,
            scaleFormula = parseFormula(raw[SCALE_KEY], SCALE_KEY, file.relativePath, functions),
            parameterFormulas = parseParameterFormulas(raw, file.relativePath, functions),
            inlineEffect = inline,
        )
    }

    private fun parseParameterFormulas(raw: Map<*, *>, fileName: String, functions: ExpressionFunctions): Map<String, PlaceholderExpression> =
        (raw[PARAMETERS_KEY] as? Map<*, *>).orEmpty().mapNotNull { (name, value) ->
            val key = name?.toString()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            parseFormula(value, "$PARAMETERS_KEY.$key", fileName, functions)?.let { key to it }
        }.toMap()

    // a string that is not a plain number is a formula
    private fun parseFormula(value: Any?, key: String, fileName: String, functions: ExpressionFunctions): PlaceholderExpression? {
        val formula = (value as? String)?.takeIf { it.isNotBlank() && it.trim().toDoubleOrNull() == null } ?: return null
        return PlaceholderExpression.compile(formula, functions) ?: run {
            logger.warning("In '$fileName': invalid expression for '$key': $formula")
            null
        }
    }

    private fun validateFormulas(formulas: List<String>, fileName: String, functions: ExpressionFunctions): Boolean {
        for (formula in formulas) {
            try {
                ExpressionEvaluator.compileOrThrow(formula, functions)
            } catch (exception: RuntimeException) {
                logger.warning("Skipping effect '$fileName': invalid formula '$formula': ${exception.message}")
                return false
            }
        }
        return true
    }

    // path prefixes the YAML location in messages, such as "layers[1]."
    private fun parseOptions(raw: Map<*, *>, primitive: ParticleEffect, path: String = ""): EffectOptions {
        val builder = EffectOptions.builder()
        parseParticle(raw[PARTICLE_KEY])?.let(builder::particle)
        raw[SCALE_KEY]?.number()?.let(builder::scale)
        raw[ROTATION_YAW_KEY]?.number()?.let(builder::rotationYaw)
        raw[ROTATION_PITCH_KEY]?.number()?.let(builder::rotationPitch)
        raw[ROTATION_ROLL_KEY]?.number()?.let(builder::rotationRoll)
        raw[DURATION_KEY]?.number()?.toLong()?.let(builder::duration)

        parseColor(raw[COLOR_KEY])?.let(builder::color)
        parseColor(raw[TO_COLOR_KEY] ?: raw[TRANSITION_COLOR_KEY])?.let(builder::toColor)
        (raw[GRADIENT_KEY] as? List<*>)?.mapNotNull(::parseColor)?.takeIf { it.isNotEmpty() }?.let(builder::gradient)
        raw[GRADIENT_INTERPOLATION_KEY]?.let { value ->
            val mode = ColorInterpolation.entries.firstOrNull { it.name.equals(value.toString().trim(), ignoreCase = true) }
            if (mode == null) logger.warning("Unknown gradientInterpolation '$value'. Expected rgb or hsv.")
            else builder.gradientInterpolation(mode)
        }
        raw[COLOR_OVER_LIFE_KEY]?.let { value ->
            val stops = (value as? List<*>)?.map { runCatching { parseColor(it) }.getOrNull() }
            if (stops == null || stops.any { it == null }) {
                logger.warning("colorOverLife must be a list of colors. Ignoring it.")
            } else builder.colorOverLife(stops.filterNotNull())
        }
        raw[SIZE_OVER_LIFE_KEY]?.let { value ->
            val stops = (value as? List<*>)?.map { it.number()?.toFloat() }
            if (stops == null || stops.any { it == null || !it.isFinite() || it < 0f }) {
                logger.warning("sizeOverLife must be a list of finite nonnegative multipliers. Ignoring it.")
            } else builder.sizeOverLife(stops.filterNotNull())
        }
        raw[DUST_SIZE_KEY]?.number()?.toFloat()?.let(builder::dustSize)

        parseMaterial(raw[MATERIAL_KEY])?.let(builder::material)
        val defaultDisplay = if (primitive is CanvasEffect) CanvasEffect.defaultDisplay() else null
        parseDisplay(raw[DISPLAY_KEY], "$path$DISPLAY_KEY", defaultDisplay)?.let(builder::display)
        parseBudgetExempt(raw[BUDGET_KEY])?.let(builder::budgetExempt)
        (raw[LOD_KEY] as? Boolean)?.let(builder::lod)

        raw[COUNT_KEY]?.number()?.toInt()?.let(builder::count)
        raw[SPEED_KEY]?.number()?.let(builder::speed)
        parseOffset(raw[OFFSET_KEY])?.let { (x, y, z) -> builder.offset(x, y, z) }

        parseVector(raw[TILT_AXIS_KEY])?.let(builder::tiltAxis)
        raw[TILT_ANGLE_KEY]?.number()?.let(builder::tiltAngle)
        if (raw.containsKey(SURFACE_PLACEMENT_KEY)) {
            builder.surfacePlacement(parseSurfacePlacement(raw[SURFACE_PLACEMENT_KEY], "$path$SURFACE_PLACEMENT_KEY"))
        }

        val parameters = parseParameters(raw[PARAMETERS_KEY])
        if (parameters.isNotEmpty()) {
            builder.parameters(parameters)
        }
        val modifiers = parseModifiers(raw[MODIFIERS_KEY])
        if (modifiers.isNotEmpty()) {
            builder.modifiers(modifiers)
        }
        return builder.build()
    }

    private fun parseSurfacePlacement(value: Any?, path: String): SurfacePlacement {
        require(value is Map<*, *>) { "$path must be a block" }
        require(value.keys.all { it in setOf("normal", "offset") }) { "$path has an unknown setting" }
        val rawNormal = value["normal"]
        require(rawNormal is Map<*, *> && rawNormal.keys.all { it in setOf("x", "y", "z") }) {
            "$path.normal must contain x, y and z"
        }
        val normal = requireNotNull(parseVector(rawNormal)) { "$path.normal must contain numeric x, y and z" }
        val offset = if (value.containsKey("offset")) {
            requireNotNull(value["offset"].number()) { "$path.offset must be numeric" }
        } else SurfacePlacement.DEFAULT_OFFSET
        return try {
            SurfacePlacement(normal, offset)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException(error.message?.replace(SURFACE_PLACEMENT_KEY, path), error)
        }
    }

    // parses a `display:` block: the layer renders display entities at its points instead of particles
    // invalid text settings are configuration errors and include their YAML path
    private fun parseDisplay(value: Any?, path: String, defaultDisplay: DisplayOptions?): DisplayOptions? {
        val node = value as? Map<*, *> ?: return defaultDisplay
        val defaultType = defaultDisplay?.type ?: DisplayOptions.Type.ITEM
        val typeName = node[TYPE_KEY]?.toString()?.trim()?.uppercase() ?: defaultType.name
        val type = runCatching { DisplayOptions.Type.valueOf(typeName) }.getOrElse {
            logger.warning("Unknown display type '$typeName' in VEngine YAML. Expected item, block, text, pixel or ribbon.")
            return null
        }
        val colorTarget = parseColorTarget(node, type, path)
        val layout = parseTextLayout(node, type, path)
        val defaults = when {
            defaultDisplay?.type == type -> defaultDisplay
            type == DisplayOptions.Type.PIXEL -> {
                val edge = DisplayOptions.DEFAULT_PIXEL_SIZE
                DisplayOptions(type = type, size = Vector(edge, edge, edge))
            }
            else -> DisplayOptions(type = type)
        }
        val brightness = node[BRIGHTNESS_KEY]
        val shadow = node[SHADOW_KEY] as? Map<*, *>
        val ribbon = type == DisplayOptions.Type.RIBBON
        val normal = when {
            "normal" !in node -> defaults.normal
            layout == DisplayOptions.TextLayout.PATH -> requireNotNull(parseNormal(node["normal"])) {
                "$path.normal must be a finite nonzero vector"
            }
            ribbon -> parseNormal(node["normal"]) ?: defaults.normal.also {
                logger.warning("Ribbon normal must be a finite nonzero vector. Using the default.")
            }
            else -> defaults.normal
        }
        return DisplayOptions(
            type = type,
            width = if (ribbon) ribbonStops(node, "width", Float.MAX_VALUE, defaults.width) else defaults.width,
            opacity = if (ribbon) ribbonStops(node, "opacity", 1f, defaults.opacity) else defaults.opacity,
            normal = normal,
            material = parseMaterial(node[MATERIAL_KEY]) ?: if (type == DisplayOptions.Type.BLOCK) Material.AMETHYST_BLOCK else defaults.material,
            text = when (val text = node[TEXT_KEY]) {
                is List<*> -> text.mapNotNull { it?.toString() }
                null -> emptyList()
                else -> listOf(text.toString())
            },
            size = parseScale(node[SIZE_KEY]) ?: defaults.size,
            rotation = parseVector(node[ROTATION_KEY]) ?: defaults.rotation,
            spin = parseVector(node[SPIN_KEY]) ?: defaults.spin,
            phase = node[PHASE_KEY].number() ?: defaults.phase,
            billboard = node[BILLBOARD_KEY]?.toString()?.trim()?.uppercase()?.let { name ->
                runCatching { Display.Billboard.valueOf(name) }
                    .onFailure { logger.warning("Unknown display billboard '$name' in VEngine YAML.") }
                    .getOrNull()
            } ?: defaults.billboard,
            blockLight = (brightness as? Map<*, *>)?.get(BLOCK_KEY).number()?.toInt() ?: brightness.number()?.toInt(),
            skyLight = (brightness as? Map<*, *>)?.get(SKY_KEY).number()?.toInt() ?: brightness.number()?.toInt(),
            glowColor = parseColor(node[GLOW_KEY]),
            interpolationTicks = node[INTERPOLATION_KEY].number()?.toInt() ?: defaults.interpolationTicks,
            viewRange = node[VIEW_RANGE_KEY].number()?.toFloat(),
            shadowRadius = shadow?.get(RADIUS_KEY).number()?.toFloat() ?: defaults.shadowRadius,
            shadowStrength = shadow?.get(STRENGTH_KEY).number()?.toFloat() ?: defaults.shadowStrength,
            textBackground = parseArgb(node[BACKGROUND_KEY]),
            textShadow = node[TEXT_SHADOW_KEY] as? Boolean ?: defaults.textShadow,
            seeThrough = node[SEE_THROUGH_KEY] as? Boolean ?: defaults.seeThrough,
            withParticles = node[PARTICLES_KEY] as? Boolean ?: defaults.withParticles,
            colorTarget = colorTarget,
            layout = layout,
        )
    }

    private fun parseNormal(value: Any?): Vector? =
        parseVector(value)?.takeIf { it.lengthSquared().let { length -> length.isFinite() && length > 0.0 } }

    private fun parseTextLayout(node: Map<*, *>, type: DisplayOptions.Type, path: String): DisplayOptions.TextLayout {
        if (LAYOUT_KEY !in node) return DisplayOptions.TextLayout.POINTS
        require(type == DisplayOptions.Type.TEXT) { "$path.layout is only supported by display type text" }
        val raw = node[LAYOUT_KEY]
        val layout = DisplayOptions.TextLayout.entries.firstOrNull { raw is String && it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("$path.layout must be points or path, found '$raw'")
        if (layout == DisplayOptions.TextLayout.PATH) {
            val text = node[TEXT_KEY]
            require(text is String && text.isNotBlank() && '\n' !in text && '\r' !in text) {
                "$path.text must be one nonempty string on a single line for layout path"
            }
        }
        return layout
    }

    private fun parseColorTarget(node: Map<*, *>, type: DisplayOptions.Type, path: String): DisplayOptions.ColorTarget {
        if (!node.containsKey(COLOR_TARGET_KEY)) return DisplayOptions.ColorTarget.NONE
        val raw = node[COLOR_TARGET_KEY]
        val target = DisplayOptions.ColorTarget.entries.firstOrNull { raw is String && it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("$path.$COLOR_TARGET_KEY must be none, text or background, found '$raw'")
        require(type == DisplayOptions.Type.TEXT) {
            "$path.$COLOR_TARGET_KEY is only supported by display type text, found ${type.name.lowercase()}"
        }
        return target
    }

    private fun ribbonStops(node: Map<*, *>, key: String, maximum: Float, default: List<Float>): List<Float> {
        if (key !in node) return default
        val raw = node[key]
        val stops = (raw as? List<*> ?: listOf(raw)).map { it.number()?.toFloat() }
        if (stops.isEmpty() || stops.any { it == null || it !in 0f..maximum }) {
            logger.warning("Invalid ribbon $key. Using the default.")
            return default
        }
        return stops.filterNotNull()
    }

    // uniform `0.5` or per-axis `{x, y, z}`
    private fun parseScale(value: Any?): Vector? {
        value.number()?.let { uniform -> return Vector(uniform, uniform, uniform) }
        return parseVector(value)
    }

    // "#AARRGGBB" (or "#RRGGBB", treated as opaque)
    private fun parseArgb(value: Any?): Color? {
        val hex = value?.toString()?.removePrefix("#") ?: return null
        val argb = hex.toLongOrNull(HEX_RADIX)?.toInt() ?: return null
        return if (hex.length > RGB_HEX_LENGTH) Color.fromARGB(argb) else Color.fromRGB(argb)
    }

    private fun parseMaterial(value: Any?): Material? {
        val name = value?.toString()?.uppercase() ?: return null
        return Material.matchMaterial(name) ?: runCatching { Material.valueOf(name) }.getOrNull()
    }

    private fun parseOffset(value: Any?): Triple<Double, Double, Double>? {
        if (value == null) return null
        if (value is Number) {
            val uniform = value.toDouble()
            return Triple(uniform, uniform, uniform)
        }
        if (value is Map<*, *>) {
            val x = value[X_KEY].number() ?: 0.0
            val y = value[Y_KEY].number() ?: 0.0
            val z = value[Z_KEY].number() ?: 0.0
            return Triple(x, y, z)
        }
        return null
    }

    private fun parseParameters(raw: Any?): Map<String, Double> {
        if (raw !is Map<*, *>) {
            return emptyMap()
        }
        return raw.entries.mapNotNull { (key, value) ->
            val parameterKey = key?.toString()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val parameterValue = value.number() ?: return@mapNotNull null
            parameterKey to parameterValue
        }.toMap()
    }

    private fun parseModifiers(raw: Any?): List<EffectModifier> {
        if (raw !is List<*>) return emptyList()
        return raw.mapNotNull { modifierNode ->
            val node = modifierNode as? Map<*, *> ?: return@mapNotNull null
            when (node[TYPE_KEY]?.toString()?.lowercase()) {
                TURBULENCE_MODIFIER -> TurbulenceModifier(
                    strength = node[STRENGTH_KEY].number() ?: DEFAULT_TURBULENCE_STRENGTH,
                    frequency = node[FREQUENCY_KEY].number() ?: DEFAULT_TURBULENCE_FREQUENCY,
                    octaves = node[OCTAVES_KEY].number()?.toInt() ?: DEFAULT_TURBULENCE_OCTAVES,
                )
                ROTATION_MODIFIER -> RotationModifier(
                    axis = parseVector(node[AXIS_KEY]) ?: DEFAULT_ROTATION_AXIS.clone(),
                    angularVelocity = node[ANGULAR_VELOCITY_KEY].number()
                        ?: node[ANGULAR_SPEED_KEY].number()
                        ?: DEFAULT_ROTATION_ANGULAR_VELOCITY,
                    initialAngle = node[INITIAL_ANGLE_KEY].number() ?: DEFAULT_ROTATION_INITIAL_ANGLE,
                    pivotOffset = parseVector(node[PIVOT_OFFSET_KEY]) ?: DEFAULT_ROTATION_PIVOT_OFFSET.clone(),
                )
                VORTEX_MODIFIER -> VortexModifier(
                    axis = parseVector(node[AXIS_KEY]) ?: DEFAULT_VORTEX_AXIS.clone(),
                    coreRadius = node[CORE_RADIUS_KEY].number() ?: DEFAULT_VORTEX_CORE_RADIUS,
                    vortexStrength = node[STRENGTH_KEY].number() ?: DEFAULT_VORTEX_STRENGTH,
                )
                "flocking" -> parseFlockingModifier(node)
                MOTION_MODIFIER -> parseMotionModifier(node)
                else -> null
            }
        }
    }

    private fun parseFlockingModifier(node: Map<*, *>): FlockingModifier? = try {
        fun setting(key: String, fallback: Double) = if (key in node) {
            requireNotNull(node[key].number()) { "$key must be numeric" }
        } else fallback
        val seed = setting("seed", FlockingModifier.DEFAULT_SEED.toDouble())
        require(seed == seed.toInt().toDouble()) { "seed must be a 32-bit integer" }
        FlockingModifier(
            radius = setting("radius", FlockingModifier.DEFAULT_RADIUS),
            separation = setting("separation", FlockingModifier.DEFAULT_SEPARATION),
            alignment = setting("alignment", FlockingModifier.DEFAULT_ALIGNMENT),
            cohesion = setting("cohesion", FlockingModifier.DEFAULT_COHESION),
            maxSpeed = setting("maxSpeed", FlockingModifier.DEFAULT_MAX_SPEED),
            seed = seed.toInt(),
        )
    } catch (error: IllegalArgumentException) {
        logger.warning("Skipping invalid flocking modifier: " + error.message)
        null
    }

    // parses a motion modifier: the whole effect glides along spawn-relative waypoints over time
    //
    //     - type: motion
    //       mode: hold | loop | ping_pong
    //       easing: ease_in_out_sine   # default for legs without their own easing
    //       path:
    //         - {x: 10, y: 0, z: 0, ticks: 40}
    //         - {x: 10, y: 5, z: 0, ticks: 20, easing: ease_out_cubic}
    private fun parseMotionModifier(node: Map<*, *>): MotionModifier? {
        val path = node[PATH_KEY] as? List<*> ?: return null
        val defaultEasing = node[EASING_KEY]?.toString()?.let(EasingType::fromString)
            ?: MotionModifier.DEFAULT_EASING
        val legs = path.mapNotNull { legNode ->
            val leg = legNode as? Map<*, *> ?: return@mapNotNull null
            val ticks = leg[TICKS_KEY].number()?.takeIf { it > 0.0 } ?: return@mapNotNull null
            val offset = Vector(
                leg[X_KEY].number() ?: 0.0,
                leg[Y_KEY].number() ?: 0.0,
                leg[Z_KEY].number() ?: 0.0,
            )
            val easing = leg[EASING_KEY]?.toString()?.let(EasingType::fromString) ?: defaultEasing
            MotionModifier.MotionLeg(offset, ticks, easing)
        }
        if (legs.isEmpty()) {
            return null
        }
        val mode = when (node[MODE_KEY]?.toString()?.trim()?.lowercase()?.replace('-', '_')) {
            MODE_LOOP -> MotionModifier.Mode.LOOP
            MODE_PING_PONG -> MotionModifier.Mode.PING_PONG
            else -> MotionModifier.Mode.HOLD
        }
        return MotionModifier(legs, mode)
    }

    private fun parseAnimation(raw: Any?): NumericAnimation {
        if (raw !is Map<*, *>) {
            return NumericAnimation.EMPTY
        }
        val inheritedLoop = raw[LOOP_KEY] as? Boolean ?: false
        val inheritedEasing = EasingType.fromString(raw[EASING_KEY]?.toString())
        val tracks = (raw[TRACKS_KEY] as? List<*>)
            ?.mapNotNull { trackNode -> parseTrack(trackNode, inheritedLoop, inheritedEasing) }
            ?: emptyList()
        return NumericAnimation(tracks)
    }

    private fun parseTrack(raw: Any?, inheritedLoop: Boolean, inheritedEasing: EasingType): NumericTrack? {
        if (raw !is Map<*, *>) {
            return null
        }
        val target = raw[TARGET_KEY]?.toString()?.takeIf(String::isNotBlank) ?: return null
        val loop = raw[LOOP_KEY] as? Boolean ?: inheritedLoop
        val trackEasing = raw[EASING_KEY]?.toString()?.let(EasingType::fromString) ?: inheritedEasing
        val keyframes = (raw[KEYFRAMES_KEY] as? List<*>)
            ?.mapNotNull(::parseKeyframe)
            ?: emptyList()
        if (keyframes.isEmpty()) {
            return null
        }
        return NumericTrack(
            target = target,
            keyframes = keyframes,
            loop = loop,
            easing = trackEasing,
        )
    }

    private fun parseKeyframe(raw: Any?): NumericKeyframe? {
        if (raw !is Map<*, *>) {
            return null
        }
        val tick = raw[TICK_KEY].number() ?: return null
        val value = raw[VALUE_KEY].number() ?: return null
        val easing = raw[EASING_KEY]?.toString()?.let(EasingType::fromString)
        return NumericKeyframe(
            tick = tick,
            value = value,
            easing = easing,
        )
    }

    private fun parseColor(value: Any?): Color? {
        if (value is Map<*, *>) {
            val red = value[RED_KEY].number()?.toInt() ?: return null
            val green = value[GREEN_KEY].number()?.toInt() ?: return null
            val blue = value[BLUE_KEY].number()?.toInt() ?: return null
            return Color.fromRGB(red.coerceColor(), green.coerceColor(), blue.coerceColor())
        }
        return value?.toString()?.removePrefix("#")?.toIntOrNull(HEX_RADIX)?.let { Color.fromRGB(it) }
    }

    private fun parseVector(value: Any?): Vector? {
        if (value !is Map<*, *>) {
            return null
        }
        val x = value[X_KEY].number() ?: return null
        val y = value[Y_KEY].number() ?: return null
        val z = value[Z_KEY].number() ?: return null
        return Vector(x, y, z)
    }

    private fun parseParticle(value: Any?): Particle? {
        val particleName = value?.toString()?.uppercase() ?: return null
        return runCatching { Particle.valueOf(particleName) }
            .onFailure { logger.warning("Unknown particle '$particleName' in VEngine YAML.") }
            .getOrNull()
    }

    private fun effectsDirectory(): File = File(dataFolder, EFFECTS_DIRECTORY)

    private fun shapesDirectory(): File = File(dataFolder, ShapeFiles.DIRECTORY)

    private fun Any?.number(): Double? = when (this) {
        is Number -> toDouble()
        is String -> toDoubleOrNull()
        else -> null
    }

    private fun Int.coerceColor(): Int = coerceIn(MIN_COLOR_CHANNEL, MAX_COLOR_CHANNEL)

    companion object {
        private val PROCEDURAL_KEYS = setOf("points", "ode", "iteration", "field")
        private fun parseFunctions(value: Any?): ExpressionFunctions {
            if (value == null) return ExpressionFunctions.EMPTY
            require(value is Map<*, *>) { "'functions' must map signatures to formula strings" }
            val definitions = value.entries.associate { (signature, body) ->
                require(signature is String && body is String) { "Function signatures and bodies must be strings" }
                signature to body
            }
            return ExpressionFunctions(definitions)
        }

        private const val FUNCTIONS_KEY = "functions"
        private const val EFFECTS_DIRECTORY = "effects"
        private const val HEX_RADIX = 16
        private const val MIN_COLOR_CHANNEL = 0
        private const val MAX_COLOR_CHANNEL = 255
        private const val MIN_START_TICKS = 0L
        private const val MIN_DURATION_TICKS = 1L
        private const val DEFAULT_START_TICKS = 0L
        private const val DEFAULT_DURATION_TICKS = 60L

        private const val ID_KEY = "id"
        private const val EFFECT_KEY = "effect"
        private const val LAYERS_KEY = "layers"
        private const val CURVE_KEY = "curve"
        private const val SURFACE_KEY = "surface"
        private const val CANVAS_KEY = "canvas"
        private const val SURFACE_PLACEMENT_KEY = "surfacePlacement"
        private const val SDF_KEY = "sdf"
        private const val F_KEY = "f"
        private const val POINTS_KEY = "points"
        private const val BOUNDS_KEY = "bounds"
        private const val DEFAULT_SDF_BOUNDS = 1.5
        private const val DEFAULT_SDF_POINTS = 600
        private const val LSYSTEM_KEY = "lsystem"
        private const val AXIOM_KEY = "axiom"
        private const val RULES_KEY = "rules"
        private const val ITERATIONS_KEY = "iterations"
        private const val ANGLE_KEY = "angle"
        private const val SPACING_KEY = "spacing"
        private const val GROWTH_KEY = "growth"
        private const val ANCHOR_KEY = "anchor"
        private const val SEED_KEY = "seed"
        private const val TO_KEY = "to"
        private const val WEIGHT_KEY = "weight"
        private const val DEFAULT_PRODUCTION_WEIGHT = 1.0
        private const val ANCHOR_BASE = "base"
        private const val ANCHOR_CENTER = "center"
        private const val DEFAULT_LSYSTEM_ITERATIONS = 4
        private const val DEFAULT_LSYSTEM_ANGLE = 25.0
        private const val DEFAULT_LSYSTEM_SIZE = 3.0
        private const val DEFAULT_LSYSTEM_SPACING = 0.08
        private const val DEFAULT_LSYSTEM_POINTS = 1500
        private const val MAX_LSYSTEM_POINTS = 4096
        private const val SHAPE_KEY = "shape"
        private val GEOMETRY_KEYS = PROCEDURAL_KEYS + setOf(CURVE_KEY, SURFACE_KEY, CANVAS_KEY, SDF_KEY, LSYSTEM_KEY, SHAPE_KEY)
        private const val IMAGE_KEY = "image"
        private const val OBJ_KEY = "obj"
        private const val SVG_KEY = "svg"
        private val SHAPE_SOURCES = listOf(IMAGE_KEY, TEXT_KEY, OBJ_KEY, SVG_KEY)
        private const val MODE_OUTLINE = "outline"
        private const val MODE_FILL = "fill"
        private const val MODE_FOURIER = "fourier"
        private const val OBJ_DEFAULT_MODE = "surface"
        private const val FONT_KEY = "font"
        private const val STYLE_KEY = "style"
        private const val FILL_RULE_KEY = "fillRule"
        private const val FILL_RULE_EVEN_ODD = "evenodd"
        private const val COLORS_KEY = "colors"
        private const val COLORS_IMAGE = "image"
        private const val COLORS_GRADIENT = "gradient"
        private const val ALPHA_KEY = "alpha"
        private const val TOLERANCE_KEY = "tolerance"
        private const val EPICYCLES_KEY = "epicycles"
        private const val PERIOD_KEY = "period"
        private const val TRAIL_KEY = "trail"
        private const val DEFAULT_SHAPE_SIZE = 3.0
        private const val DEFAULT_SHAPE_POINTS = 1200
        private const val MAX_SHAPE_POINTS = 4096
        private const val DEFAULT_IMAGE_ALPHA = 0.5
        private const val DEFAULT_IMAGE_TOLERANCE = 0.1
        private const val DEFAULT_EPICYCLES = 100
        private const val DEFAULT_FOURIER_PERIOD = 200.0
        private const val DEFAULT_FOURIER_SPACING = 0.12
        private const val DEFAULT_FOURIER_SAMPLES = 1024
        private const val MIN_FOURIER_SAMPLES = 64
        private const val MAX_FOURIER_SAMPLES = 4096
        private const val VARIABLES_KEY = "variables"
        private const val SAMPLES_KEY = "samples"
        private const val SAMPLES_X_KEY = "samplesX"
        private const val RANGE_KEY = "range"
        private const val MIN_KEY = "min"
        private const val MAX_KEY = "max"
        private const val MIN_SAMPLES = 4
        private const val DEFAULT_ANGULAR_SPEED = 0.05
        private const val DEFAULT_FORMULA_X = "0"
        private const val DEFAULT_FORMULA_Y = "0"
        private const val DEFAULT_FORMULA_Z = "0"
        private val DEFAULT_RANGE = ParamRange(0.0, MathUtils.TAU)
        private val DEFAULT_CURVE_VARIABLES = listOf("t")
        private val DEFAULT_SURFACE_VARIABLES = listOf("theta", "phi")
        private val DEFAULT_CURVE_SAMPLES = listOf(64)
        private val DEFAULT_SURFACE_SAMPLES = listOf(40, 20)
        private val PARAMETRIC_TYPES = setOf("parametric", "parametric_curve", "parametric_surface")
        private const val START_KEY = "start"
        private const val AFTER_KEY = "after"
        private const val EMITTERS_KEY = "emitters"
        private const val THEN_KEY = "then"
        private const val EVERY_KEY = "every"
        private const val DELAY_KEY = "delay"
        private const val DURATION_KEY = "duration"
        private const val PARTICLE_KEY = "particle"
        private const val COLOR_KEY = "color"
        private const val SCALE_KEY = "scale"
        private const val ROTATION_YAW_KEY = "rotationYaw"
        private const val ROTATION_PITCH_KEY = "rotationPitch"
        private const val ROTATION_ROLL_KEY = "rotationRoll"
        private const val TILT_AXIS_KEY = "tiltAxis"
        private const val TILT_ANGLE_KEY = "tiltAngle"
        private const val PARAMETERS_KEY = "parameters"
        private const val MODIFIERS_KEY = "modifiers"
        private const val ANIMATION_KEY = "animation"
        private const val TRACKS_KEY = "tracks"
        private const val TARGET_KEY = "target"
        private const val KEYFRAMES_KEY = "keyframes"
        private const val TICK_KEY = "tick"
        private const val VALUE_KEY = "value"
        private const val AGE_KEY = "age"
        private const val LOOP_KEY = "loop"
        private const val TYPE_KEY = "type"
        private const val FOLLOW_KEY = "follow"
        private const val STOP_WITH_ENTITY_KEY = "stopWithEntity"
        private const val RED_KEY = "r"
        private const val GREEN_KEY = "g"
        private const val BLUE_KEY = "b"
        private const val X_KEY = "x"
        private const val Y_KEY = "y"
        private const val Z_KEY = "z"
        private const val STRENGTH_KEY = "strength"
        private const val FREQUENCY_KEY = "frequency"
        private const val OCTAVES_KEY = "octaves"
        private const val AXIS_KEY = "axis"
        private const val ANGULAR_VELOCITY_KEY = "angularVelocity"
        private const val ANGULAR_SPEED_KEY = "angularSpeed"
        private const val INITIAL_ANGLE_KEY = "initialAngle"
        private const val PIVOT_OFFSET_KEY = "pivotOffset"
        private const val EASING_KEY = "easing"
        private const val TO_COLOR_KEY = "toColor"
        private const val GRADIENT_KEY = "gradient"
        private const val GRADIENT_INTERPOLATION_KEY = "gradientInterpolation"
        private const val COLOR_OVER_LIFE_KEY = "colorOverLife"
        private const val SIZE_OVER_LIFE_KEY = "sizeOverLife"
        private const val TRANSITION_COLOR_KEY = "transitionColor"
        private const val DUST_SIZE_KEY = "dustSize"
        private const val MATERIAL_KEY = "material"
        private const val COUNT_KEY = "count"
        private const val OFFSET_KEY = "offset"
        private const val SPEED_KEY = "speed"
        private const val DISPLAY_KEY = "display"
        private const val BUDGET_KEY = "budget"
        private const val BUDGET_EXEMPT = "exempt"
        private const val BUDGET_NORMAL = "normal"
        private const val LOD_KEY = "lod"
        private const val TEXT_KEY = "text"
        private const val LAYOUT_KEY = "layout"
        private const val SIZE_KEY = "size"
        private const val ROTATION_KEY = "rotation"
        private const val SPIN_KEY = "spin"
        private const val PHASE_KEY = "phase"
        private const val BILLBOARD_KEY = "billboard"
        private const val BRIGHTNESS_KEY = "brightness"
        private const val BLOCK_KEY = "block"
        private const val SKY_KEY = "sky"
        private const val GLOW_KEY = "glow"
        private const val INTERPOLATION_KEY = "interpolation"
        private const val VIEW_RANGE_KEY = "viewRange"
        private const val SHADOW_KEY = "shadow"
        private const val RADIUS_KEY = "radius"
        private const val BACKGROUND_KEY = "background"
        private const val TEXT_SHADOW_KEY = "textShadow"
        private const val SEE_THROUGH_KEY = "seeThrough"
        private const val PARTICLES_KEY = "particles"
        private const val COLOR_TARGET_KEY = "colorTarget"
        private const val RGB_KEY = "rgb"
        private val RGB_FIELDS = PointRgb.CHANNEL_NAMES + RANGE_KEY
        private val CANVAS_FIELDS = setOf(RGB_KEY, VALUE_KEY, ALPHA_KEY, PARAMETERS_KEY)
        private const val RGB_HEX_LENGTH = 6

        private const val TURBULENCE_MODIFIER = "turbulence"
        private const val ROTATION_MODIFIER = "rotation"
        private const val DEFAULT_TURBULENCE_STRENGTH = 0.12
        private const val DEFAULT_TURBULENCE_FREQUENCY = 0.35
        private const val DEFAULT_TURBULENCE_OCTAVES = 4
        private const val DEFAULT_ROTATION_ANGULAR_VELOCITY = 0.05
        private const val DEFAULT_ROTATION_INITIAL_ANGLE = 0.0
        private val DEFAULT_ROTATION_AXIS = Vector(0.0, 1.0, 0.0)
        private val DEFAULT_ROTATION_PIVOT_OFFSET = Vector(0.0, 0.0, 0.0)
        private const val VORTEX_MODIFIER = "vortex"
        private const val MOTION_MODIFIER = "motion"
        private const val PATH_KEY = "path"
        private const val TICKS_KEY = "ticks"
        private const val MODE_KEY = "mode"
        private const val MODE_LOOP = "loop"
        private const val MODE_PING_PONG = "ping_pong"
        private const val CORE_RADIUS_KEY = "coreRadius"
        private const val DEFAULT_VORTEX_CORE_RADIUS = 1.2
        private const val DEFAULT_VORTEX_STRENGTH = 0.15
        private val DEFAULT_VORTEX_AXIS = Vector(0.0, 1.0, 0.0)
    }
}
