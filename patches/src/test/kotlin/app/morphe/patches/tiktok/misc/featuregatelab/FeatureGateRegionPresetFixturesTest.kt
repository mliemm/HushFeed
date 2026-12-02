package app.morphe.patches.tiktok.misc.featuregatelab

import app.morphe.Fixtures
import app.morphe.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The native readers behind the scrolling comments and several-photos presets on TikTok 48.0.4
 * (#98): which key each reads, through which AB read, and which values turn the feature on.
 */
class FeatureGateRegionPresetFixturesTest {
    private val app by lazy {
        val container = Fixtures.dexContainer(Fixtures.apkOf("48.0.4"), Opcodes.getDefault())
        val owners = setOf(
            DANMAKU_READ, DANMAKU_HOLDER, DANMAKU_STRATEGY, LANDSCAPE_READ, DANMAKU_SERVICE, AWEME,
            PHOTOS_READ, PHOTOS_GATE, PHOTO_COUNT, PUBLISH, KEYBOARD, TAB_READ, AB_READS, AB_CALLBACK,
            TAG_TRIGGER, FEED_TAG_GATE, FEED_TAG_READ, AFTER_BLOCK_HOLDER, AFTER_BLOCK_READ, VISION_GATE, VISION_READ,
        )
        container.dexEntryNames.flatMap { entry ->
            container.getEntry(entry)!!.dexFile.classes.filter { it.type in owners }
        }.associateBy { it.type }.also { assertEquals(owners, it.keys) }
    }

    @Test
    fun `danmaku_exp is the INT read whose groups one and two turn scrolling comments on`() {
        val read = method(DANMAKU_READ, "invoke")
        assertEquals(listOf("danmaku_exp"), read.strings())
        assertEquals(AB_INT_READ, read.calls().single { it.returnType == "I" }.toString())

        val holder = method(DANMAKU_HOLDER, "<clinit>")
        assertTrue("the holder's lazy group", holder.created().containsAll(listOf(DANMAKU_READ, "LX/0DJu;", "LX/0DJw;", "LX/0DJz;")))
        // The master is the holder's own LIZIZ now, not a lambda of its own, so nothing creates
        // it. It memoizes its answer: the guard, the lazy, the cached Boolean and the lock.
        assertEquals("the master memoizes its answer", listOf("$DANMAKU_HOLDER->LJ:I", "$DANMAKU_HOLDER->LJIIL:LX/001Z;",
            "$DANMAKU_HOLDER->LIZLLL:Ljava/lang/Boolean;", "$DANMAKU_HOLDER->LJIIIIZZ:Ljava/lang/Object;"),
            method(DANMAKU_HOLDER, "LIZIZ").fields().filter { it.startsWith(DANMAKU_HOLDER) }.distinct())
        assertEquals("the service asks the master", "$DANMAKU_HOLDER->LIZIZ()Z",
            method(DANMAKU_SERVICE, "LJFF").calls().single().toString())

        // The master keeps TikTok's own strategy switch, which moved out of it into
        // LX/0DEh;->LIZ, and ends on group 1 or group 2.
        val master = method(DANMAKU_HOLDER, "LIZIZ")
        val strategy = method(DANMAKU_STRATEGY, "LIZ")
        assertTrue("TikTok's strategy switch still decides first", "strategy_control_enable_danmaku" in strategy.strings())
        assertTrue("the master asks the strategy switch", "$DANMAKU_STRATEGY->LIZ()V" in master.calls().map { it.toString() })
        val code = master.implementation!!.instructions.toList()
        val groupReads = code.indices.filter { code[it].getReference<MethodReference>()?.toString() == "$DANMAKU_HOLDER->LIZ()I" }
        assertEquals("the group is read twice at the end", 2, groupReads.size)
        // Each read is followed by its comparison, with the literal loaded in between on trill.
        val comparisons = groupReads.map { at -> (at until code.size).first { code[it].opcode == Opcode.IF_EQ } }
        val first = comparisons[0]
        val second = comparisons[1]
        // The first comparison's 1 is also what the shared landing passes to Boolean.valueOf.
        assertEquals("the first comparison is with 1", 1, literalIn(code, first, (code[first] as TwoRegisterInstruction).registerB))
        assertEquals("the second comparison is with 2", 2, literalIn(code, second, (code[second] as TwoRegisterInstruction).registerB))
        val addresses = code.runningFold(0) { address, instruction -> address + instruction.codeUnits }
        val landing = { at: Int -> addresses[at] + (code[at] as OffsetInstruction).codeOffset }
        assertEquals("both comparisons land in the same place", landing(first), landing(second))
        assertEquals("Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;",
            code[addresses.indexOf(landing(first))].getReference<MethodReference>().toString())
    }

    @Test
    fun `landscape videos count only after the master and only for value one`() {
        val read = method(LANDSCAPE_READ, LANDSCAPE_METHOD)
        assertEquals(listOf("landscape_support_danmaku"), read.strings())
        assertEquals(AB_INT_READ, read.calls().single { it.returnType == "I" }.toString())
        for (master in listOf(false, true)) for (value in -1..3) {
            assertEquals("master=$master value=$value", master && value == 1, run(read) { call, _ ->
                when (call.toString()) {
                    "LX/05Sw;->LJFF()Z" -> if (master) 1 else 0
                    "Lls4/m;->LJIIIZ()Lls4/m;" -> Any()
                    AB_INT_READ -> value
                    "Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;" -> null
                    else -> error("Unexpected call: $call")
                }
            })
        }
    }

    @Test
    fun `each video still carries its own server flag for scrolling comments`() {
        assertEquals(listOf("$AWEME->isSupportDanmaku:Z"), method(AWEME, "isSupportDanmaku").fields())
        // LJIIIZ is a debug-service call on trill, so the flag is read from the three per-video
        // gates that still ask it, each before it asks the master.
        for (name in listOf("LJIILLIIL", "LJJI", "LJJII")) {
            val perVideo = method(DANMAKU_SERVICE, name).calls().map { it.toString() }
            assertEquals("$name reads the video's flag before the master", "$AWEME->isSupportDanmaku()Z", perVideo.first())
            assertTrue("$name asks the master", "$DANMAKU_HOLDER->LIZIZ()Z" in perVideo)
        }
    }

    @Test
    fun `comment_multi_photo_group turns several photos on for group two only`() {
        val read = method(PHOTOS_READ, "invoke")
        assertEquals(listOf("comment_multi_photo_group"), read.strings())
        assertEquals(AB_INT_READ, read.calls().single { it.returnType == "I" }.toString())
        assertTrue(method(PHOTOS_GATE, "<clinit>").created().contains(PHOTOS_READ))

        // The gate is the holder's LIZIZ now: LIZ is the memoized int read and LIZIZ turns it
        // into the boolean the callers ask for.
        val gate = method(PHOTOS_GATE, "LIZIZ")
        for (group in -1..4) {
            assertEquals("group $group", group == 2, run(gate) { call, _ ->
                when (call.toString()) {
                    "$PHOTOS_GATE->LIZ()I" -> group
                    else -> error("Unexpected call: $call")
                }
            })
        }
        // The keyboard asks the gate from nine places on trill. onViewCreated is still the
        // lifecycle entry, and Is is the small ()Z helper that reads the gate first.
        for (name in listOf("Is", "onViewCreated")) {
            assertTrue("$KEYBOARD $name reads the gate", reads(KEYBOARD, name, "$PHOTOS_GATE->LIZIZ()Z"))
        }
        // Publishing asks a helper that takes the photo count from three places, and the helper
        // asks the gate when there's more than one photo.
        for (name in listOf("Aa3", "K12", "sa3")) {
            assertTrue("$PUBLISH $name counts the photos", reads(PUBLISH, name, "$PHOTO_COUNT->LIZIZ(I)Z"))
        }
        assertTrue("$PHOTO_COUNT reads the gate", reads(PHOTO_COUNT, "LIZIZ", "$PHOTOS_GATE->LIZIZ()Z"))
    }

    @Test
    fun `a paused video's search tag needs enable_vision_search and the feed tag at one`() {
        for ((read, key) in listOf(VISION_READ to "enable_vision_search", FEED_TAG_READ to "visual_search_enable_feed_tag",
            AFTER_BLOCK_READ to "show_tag_after_circle_search_block")) {
            val invoke = method(read, "invoke")
            assertEquals(listOf(key), invoke.strings())
            assertEquals(AB_INT_READ, invoke.calls().single { it.returnType == "I" }.toString())
        }
        for ((holder, read) in listOf(VISION_GATE to VISION_READ, FEED_TAG_GATE to FEED_TAG_READ,
            AFTER_BLOCK_HOLDER to AFTER_BLOCK_READ)) {
            assertTrue("$holder keeps $read as its lazy", method(holder, "<clinit>").created().contains(read))
        }

        // The tag is mounted only when TikTok's visual search part is there and both gates pass.
        val trigger = method(TAG_TRIGGER, TAG_TRIGGER_METHOD)
        for (loaded in listOf(false, true)) for (feedTag in listOf(false, true)) for (vision in listOf(false, true)) {
            assertEquals("loaded=$loaded feedTag=$feedTag vision=$vision", loaded && feedTag && vision,
                run(trigger) { call, _ ->
                    when (call.toString()) {
                        "$VISUAL_SEARCH_LOADED->LIZIZ()Z" -> loaded.toInt()
                        "Ljava/lang/Object;->getClass()Ljava/lang/Class;" -> Any()
                        "$FEED_TAG_GATE->LIZ()Z" -> feedTag.toInt()
                        "$VISION_GATE->LIZ()Z" -> vision.toInt()
                        else -> error("Unexpected call: $call")
                    }
                })
        }

        val vision = method(VISION_GATE, "LIZ")
        for (value in -1..3) {
            assertEquals("enable_vision_search=$value", value == 1, run(vision) { call, args ->
                when (call.toString()) {
                    "LX/001Z;->getValue()Ljava/lang/Object;" -> value
                    "Ljava/lang/Integer;->intValue()I" -> args.single()
                    else -> error("Unexpected call: $call")
                }
            })
        }

        // The feed tag at 1 comes first. A home page that blocks Circle to Search then takes
        // show_tag_after_circle_search_block at 1, which the gate asks the holder's LIZ for
        // rather than reading the holder's lazy itself. Anything else falls to the server's
        // Crowd: none at all lets it through, and so does enableVTag (or enableFallbackVTag)
        // from 100 to 199.
        val gate = method(FEED_TAG_GATE, "LIZ")
        for (feedTag in 0..2) for (blocked in listOf(false, true)) for (after in 0..2) for (crowd in listOf(null, 0, 150)) {
            val expected = feedTag == 1 && ((blocked && after == 1) || crowd == null || crowd == 150)
            val field = { read: FieldReference, _: Any? ->
                when (read.toString()) {
                    "$CROWD->enableVTag:Ljava/lang/Integer;", "$CROWD->enableFallbackVTag:Ljava/lang/Integer;" -> Boxed(crowd!!)
                    else -> error("Unexpected field read: $read")
                }
            }
            assertEquals("feedTag=$feedTag blocked=$blocked after=$after crowd=$crowd", expected, run(gate, field) { call, args ->
                when (call.toString()) {
                    "LX/001Z;->getValue()Ljava/lang/Object;" -> when (args.single()) {
                        "$FEED_TAG_GATE->LJ:LX/001Z;" -> feedTag
                        else -> error("Unexpected lazy: ${args.single()}")
                    }
                    // The lazy and the Crowd fields are both Integers on trill.
                    "Ljava/lang/Integer;->intValue()I" -> when (val read = args.single()) {
                        is Boxed -> read.value
                        else -> read
                    }
                    "$SERVICES->get()$SERVICES" -> Any()
                    "$SERVICES->getService(Ljava/lang/Class;)Ljava/lang/Object;" -> Any()
                    "Lcom/ss/android/ugc/aweme/spi/IHomePageService;->LIZIZ()Z" -> blocked.toInt()
                    "Ljava/lang/Object;->getClass()Ljava/lang/Class;" -> Any()
                    "LX/063K;->LIZ()$CROWD" -> if (crowd == null) null else Any()
                    "$AFTER_BLOCK_HOLDER->LIZ()I" -> after
                    else -> error("Unexpected call: $call")
                }
            })
        }
    }

    @Test
    fun `the home tab rows are a TabConfig read through the typed object getter the Lab hooks`() {
        val read = method(TAB_READ, "invoke")
        assertEquals(listOf("tab_fcp_config_v2"), read.strings())
        assertTrue("read as a TabConfig", read.implementation!!.instructions.any {
            it.opcode == Opcode.CONST_CLASS && it.getReference<TypeReference>()?.type == TAB_CONFIG
        })
        assertEquals("$AB_READS->LJIJJLI(ZLjava/lang/String;ILjava/lang/Class;Ljava/lang/Object;I)Ljava/lang/Object;",
            read.calls().single { it.returnType == "Ljava/lang/Object;" }.toString())
        // That read's callback goes on to the App AB class's (String, boolean, boolean, Class, int)
        // getter, the shape FeatureGateLabPatch hooks for OBJECT rules.
        assertTrue("the callback reads through LJIJ", app.getValue(AB_CALLBACK).methods.any { callback ->
            callback.implementation?.let { callback.calls() }.orEmpty()
                .any { it.toString() == "$AB_READS->LJIJ(ZLjava/lang/String;Ljava/lang/Class;I)Ljava/lang/Object;" }
        })
        val typed = method(AB_READS, "LJIJ").calls().filter { it.returnType == "Ljava/lang/Object;" }
            .distinctBy { it.toString() }.single()
        assertEquals(listOf("Ljava/lang/String;", "Z", "Z", "Ljava/lang/Class;", "I"),
            typed.parameterTypes.map { it.toString() })
    }

    private fun method(owner: String, name: String): Method = app.getValue(owner).methods.single { it.name == name }

    private fun reads(owner: String, name: String, call: String) = app.getValue(owner).methods
        .filter { it.name == name }.any { candidate -> candidate.calls().any { it.toString() == call } }

    private fun Method.calls() = implementation!!.instructions.mapNotNull { it.getReference<MethodReference>() }

    private fun Method.strings() = implementation!!.instructions.mapNotNull { it.getReference<StringReference>()?.string }

    private fun Method.fields() = implementation!!.instructions.mapNotNull { it.getReference<FieldReference>()?.toString() }

    private fun Method.created() = implementation!!.instructions.filter { it.opcode == Opcode.NEW_INSTANCE }
        .mapNotNull { it.getReference<TypeReference>()?.type }

    /** The literal last written to [register] before [index], in code order. */
    private fun literalIn(code: List<Instruction>, index: Int, register: Int): Int {
        for (i in index - 1 downTo 0) {
            val writer = code[i]
            if (writer is OneRegisterInstruction && writer.registerA == register && writer.opcode.setsRegister()) {
                return (writer as? NarrowLiteralInstruction)?.narrowLiteral ?: error("v$register comes from ${writer.opcode}")
            }
        }
        error("v$register is never written")
    }

    private fun Boolean.toInt() = if (this) 1 else 0

    /** A boxed Integer a native gate null-checks before unboxing it. */
    private data class Boxed(val value: Int)

    /**
     * Runs a small native gate to its return, with each call answered by [answer] (booleans as
     * 0 and 1) and each object field read by [field]. Boolean.valueOf passes its argument
     * through, a static object read leaves the field's name in its register, and the int guard
     * a memoized gate opens with reads as its unset default.
     */
    private fun run(
        method: Method,
        field: (FieldReference, Any?) -> Any? = { read, _ -> error("Unexpected field read: $read") },
        answer: (MethodReference, List<Any?>) -> Any?,
    ): Boolean {
        val implementation = method.implementation!!
        val code = implementation.instructions.toList()
        val addresses = code.runningFold(0) { address, instruction -> address + instruction.codeUnits }.dropLast(1)
        val registers = arrayOfNulls<Any>(implementation.registerCount)
        var result: Any? = null
        var index = 0
        repeat(200) {
            val instruction = code[index]
            var branch = false
            when (instruction.opcode) {
                Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST -> registers[(instruction as OneRegisterInstruction).registerA] =
                    (instruction as NarrowLiteralInstruction).narrowLiteral
                Opcode.CONST_STRING, Opcode.CONST_STRING_JUMBO ->
                    registers[(instruction as OneRegisterInstruction).registerA] = instruction.getReference<StringReference>()!!.string
                Opcode.SGET_OBJECT -> registers[(instruction as OneRegisterInstruction).registerA] =
                    instruction.getReference<FieldReference>()!!.toString()
                // The memoization guard every trill gate opens with is kt_lazy_load_exp, unset
                // by default, so the gate takes its lazy path.
                Opcode.SGET -> registers[(instruction as OneRegisterInstruction).registerA] = -1
                Opcode.CONST_CLASS -> registers[(instruction as OneRegisterInstruction).registerA] = Any()
                Opcode.IGET_OBJECT -> {
                    instruction as TwoRegisterInstruction
                    registers[instruction.registerA] = field(instruction.getReference<FieldReference>()!!, registers[instruction.registerB])
                }
                Opcode.CHECK_CAST -> Unit
                Opcode.INVOKE_STATIC, Opcode.INVOKE_VIRTUAL, Opcode.INVOKE_INTERFACE,
                Opcode.INVOKE_STATIC_RANGE, Opcode.INVOKE_VIRTUAL_RANGE, Opcode.INVOKE_INTERFACE_RANGE -> {
                    val call = instruction.getReference<MethodReference>()!!
                    val args = when (instruction) {
                        is RegisterRangeInstruction -> (0 until instruction.registerCount).map { registers[instruction.startRegister + it] }
                        is FiveRegisterInstruction -> listOf(instruction.registerC, instruction.registerD, instruction.registerE,
                            instruction.registerF, instruction.registerG).take(instruction.registerCount).map { registers[it] }
                        else -> error("Unexpected invoke shape")
                    }
                    result = if (call.toString() == "Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;") args.single()
                    else answer(call, args)
                }
                Opcode.MOVE_RESULT, Opcode.MOVE_RESULT_OBJECT -> registers[(instruction as OneRegisterInstruction).registerA] = result
                Opcode.IF_EQ, Opcode.IF_NE -> {
                    instruction as TwoRegisterInstruction
                    val equal = registers[instruction.registerA] == registers[instruction.registerB]
                    branch = if (instruction.opcode == Opcode.IF_EQ) equal else !equal
                }
                Opcode.IF_GT, Opcode.IF_GE -> {
                    instruction as TwoRegisterInstruction
                    val a = registers[instruction.registerA] as Int
                    val b = registers[instruction.registerB] as Int
                    branch = if (instruction.opcode == Opcode.IF_GT) a > b else a >= b
                }
                Opcode.IF_EQZ, Opcode.IF_NEZ -> {
                    val value = registers[(instruction as OneRegisterInstruction).registerA]
                    val zero = value == null || value == 0
                    branch = if (instruction.opcode == Opcode.IF_EQZ) zero else !zero
                }
                Opcode.IF_GEZ, Opcode.IF_LTZ -> {
                    val value = registers[(instruction as OneRegisterInstruction).registerA] as Int
                    branch = if (instruction.opcode == Opcode.IF_GEZ) value >= 0 else value < 0
                }
                Opcode.GOTO, Opcode.GOTO_16 -> branch = true
                Opcode.RETURN, Opcode.RETURN_OBJECT -> return (registers[(instruction as OneRegisterInstruction).registerA] as Int) != 0
                else -> error("Unexpected native gate instruction: ${instruction.opcode}")
            }
            index = if (branch) addresses.indexOf(addresses[index] + (instruction as OffsetInstruction).codeOffset)
                .also { check(it >= 0) { "Native gate branch does not target an instruction" } } else index + 1
        }
        error("Native gate did not return")
    }

    private companion object {
        const val AB_INT_READ = "Lls4/m;->LJIIJJI(IILjava/lang/String;Z)I"
        const val DANMAKU_READ = "LX/0DJs;"
        const val DANMAKU_HOLDER = "LX/0DEB;"
        const val DANMAKU_STRATEGY = "LX/0DEh;"
        const val LANDSCAPE_READ = "LX/1EFC;"
        const val LANDSCAPE_METHOD = "invoke"
        const val DANMAKU_SERVICE = "Lcom/ss/android/ugc/aweme/service/DanmakuServiceImpl;"
        const val AWEME = "Lcom/ss/android/ugc/aweme/feed/model/Aweme;"
        const val PHOTOS_READ = "LX/0GfM;"
        const val PHOTOS_GATE = "LX/0GfL;"
        const val PHOTO_COUNT = "LX/1HCh;"
        const val PUBLISH = "Lcom/ss/android/ugc/aweme/commentv2/commentlist/viewmodel/CommentPublishViewModel;"
        const val KEYBOARD = "Lcom/ss/android/ugc/aweme/comment/keyboard/keyboardv2/refactor/PortraitInputKeyboard;"
        const val TAB_READ = "LX/00sG;"
        const val TAB_CONFIG = "Lcom/ss/android/ugc/aweme/experiment/TabConfig;"
        const val AB_READS = "Lls4/m;"
        const val AB_CALLBACK = "LX/01rM;"
        const val TAG_TRIGGER = "Lcom/ss/android/ugc/aweme/search/entry/visualsearch/ui/SearchVisualTagComponentTrigger;"
        const val TAG_TRIGGER_METHOD = "vr"
        const val VISUAL_SEARCH_LOADED = "LX/06Fe;"
        const val FEED_TAG_GATE = "LX/061h;"
        const val FEED_TAG_READ = "LX/0639;"
        const val AFTER_BLOCK_HOLDER = "LX/0CF4;"
        const val AFTER_BLOCK_READ = "LX/0COp;"
        const val VISION_GATE = "LX/05mL;"
        const val VISION_READ = "LX/05mg;"
        const val CROWD = "Lcom/ss/android/ugc/aweme/config/Crowd;"
        const val SERVICES = "Lcom/ss/android/ugc/aweme/framework/services/ServiceManager;"
    }
}
