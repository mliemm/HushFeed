package app.morphe.patches.tiktok.interaction.resume

import app.morphe.util.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.util.getReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Where the positions live is read off the host's own put, whatever the build calls it. */
class ProgressStoreTest {
    /** The names on one build: the holder, its Lazy and its record type. */
    private class Build(
        val holder: String,
        val lazy: String,
        val record: String,
        val aid: String = "LJFF",
    ) {
        /** The lines that leave the cache in [register], as this build writes them. */
        fun cacheLoad(register: String, type: String = "Landroid/util/LruCache;") =
            if (lazy.isEmpty()) {
                "invoke-static {}, $holder->LJFF()Landroid/util/LruCache;\n" +
                    "move-result-object $register"
            } else {
                "sget-object $register, $holder->LIZLLL:$lazy\n" +
                    "invoke-interface {$register}, $lazy->getValue()Ljava/lang/Object;\n" +
                    "move-result-object $register\n" +
                    "check-cast $register, $type"
            }
    }

    private val v4623 = Build("LX/195L;", "LX/0BZg;", "LX/0Lrv;")
    private val v4683 = Build("LX/0MRr;", "LX/0fgG;", "LX/0MTz;")

    @Test
    fun `the store is read off the put that ends the progress callback`() {
        val store = storeOf(v4623)
        assertEquals(
            "sget-object v0, LX/195L;->LIZLLL:LX/0BZg;\n" +
                "invoke-interface {v0}, LX/0BZg;->getValue()Ljava/lang/Object;\n" +
                "move-result-object v0\n" +
                "check-cast v0, Landroid/util/LruCache;",
            store.cacheLoad,
        )
        assertEquals("LX/195L;->LJ:LX/0Lrv;", store.lastRecord.smali())
        assertEquals("LX/195L;->LJFF:Ljava/lang/String;", store.lastAid.smali())
    }

    @Test
    fun `the names follow the build rather than being written down`() {
        // 46.8.3, where every one of the three classes has another name and LX/0Lze; is a
        // class with no fields at all.
        val store = storeOf(v4683)
        assertEquals(
            "sget-object v0, LX/0MRr;->LIZLLL:LX/0fgG;\n" +
                "invoke-interface {v0}, LX/0fgG;->getValue()Ljava/lang/Object;\n" +
                "move-result-object v0\n" +
                "check-cast v0, Landroid/util/LruCache;",
            store.cacheLoad,
        )
        assertEquals("LX/0MRr;->LJ:LX/0MTz;", store.lastRecord.smali())
        assertEquals("LX/0MRr;->LJFF:Ljava/lang/String;", store.lastAid.smali())
    }

    @Test
    fun `a cache behind a static getter is read the same way`() {
        // 48.0.2's Play build: no Lazy, a static getter on the holder answering the LruCache.
        val build = Build("LX/05KP;", "", "LX/0QLg;", aid = "LJII")
        val store = storeOf(build)
        assertEquals(
            "invoke-static {}, LX/05KP;->LJFF()Landroid/util/LruCache;\nmove-result-object v0",
            store.cacheLoad,
        )
        assertEquals("LX/05KP;->LJ:LX/0QLg;", store.lastRecord.smali())
        assertEquals("LX/05KP;->LJII:Ljava/lang/String;", store.lastAid.smali())
    }

    @Test
    fun `a stored value that is not the store's own static is refused`() {
        val build = v4623
        val progress = progress(build, recordSource = "LX/Elsewhere;->LJ:${build.record}")
        assertRefused("is not read out of a static of ${build.holder}") { storeOf(build, progress) }
    }

    @Test
    fun `a reader that writes two strings beside the record is refused`() {
        val build = v4623
        val reader = reader(build, extra = "sput-object v1, ${build.holder}->LJII:Ljava/lang/String;")
        assertRefused("write one String static beside the record, found 2") {
            storeOf(build, holder = holder(build, reader))
        }
    }

    @Test
    fun `a cache that is not an LruCache is refused`() {
        val build = v4623
        val progress = progress(build, cacheType = "Ljava/util/HashMap;")
        assertRefused("is cast to Ljava/util/HashMap;, not LruCache") { storeOf(build, progress) }
    }

    private fun storeOf(
        build: Build,
        progress: MutableMethod = progress(build),
        holder: ClassDef = holder(build, reader(build)),
    ): ProgressStore {
        val instructions = progress.implementation!!.instructions.toList()
        val putIndex = instructions.indexOfLast { it.getReference<MethodReference>()?.name == "put" }
        return progressStoreAt(progress, putIndex) { type -> if (type == holder.type) holder else null }
    }

    /** The tail of onPlayProgressChange on both builds, from the record being made to its put. */
    private fun progress(
        build: Build,
        recordSource: String = "${build.holder}->LJ:${build.record}",
        cacheType: String = "Landroid/util/LruCache;",
    ) = MutableMethod(
        ImmutableMethod(
            "Lcom/ss/android/ugc/aweme/feed/controller/PlayerController;",
            "onPlayProgressChange",
            listOf("Ljava/lang/String;", "J", "J").map { ImmutableMethodParameter(it, null, null) },
            "V",
            AccessFlags.PUBLIC.value,
            null,
            null,
            ImmutableMethodImplementation(37, emptyList(), null, null),
        ),
    ).apply {
        addInstructions(
            """
                new-instance v14, ${build.record}
                const-wide/16 v0, 0x0
                const-wide/16 v5, 0x0
                invoke-direct {v14, v0, v1, v5, v6}, ${build.record}-><init>(JJ)V
                sput-object v14, ${build.holder}->LJ:${build.record}
                ${build.cacheLoad("v14", cacheType)}
                invoke-virtual {v3}, Lcom/ss/android/ugc/aweme/feed/model/Aweme;->getAid()Ljava/lang/String;
                move-result-object v6
                sget-object v5, $recordSource
                invoke-virtual {v14, v6, v5}, Landroid/util/LruCache;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                return-void
            """,
        )
    }

    /** The holder's reader: the last record when the aid matches, else the cache's, remembered. */
    private fun reader(build: Build, extra: String = "") = MutableMethod(
        ImmutableMethod(
            build.holder,
            "LIZ",
            listOf(ImmutableMethodParameter("Ljava/lang/String;", null, null)),
            build.record,
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(2, emptyList(), null, null),
        ),
    ).apply {
        addInstructions(
            """
                ${build.cacheLoad("v0")}
                invoke-virtual {v0, v1}, Landroid/util/LruCache;->get(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v0
                check-cast v0, ${build.record}
                sput-object v0, ${build.holder}->LJ:${build.record}
                sput-object v1, ${build.holder}->${build.aid}:Ljava/lang/String;
                $extra
                return-object v0
            """,
        )
    }

    /** A second static on the holder that writes a String of its own, and is not the reader. */
    private fun pauser(build: Build) = MutableMethod(
        ImmutableMethod(
            build.holder,
            "LIZIZ",
            listOf(ImmutableMethodParameter("Ljava/lang/String;", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(1, emptyList(), null, null),
        ),
    ).apply {
        addInstructions(
            """
                sput-object v0, ${build.holder}->LJIIIIZZ:Ljava/lang/String;
                return-void
            """,
        )
    }

    private fun holder(build: Build, reader: MutableMethod): ClassDef = ImmutableClassDef(
        build.holder,
        AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
        "Ljava/lang/Object;",
        null,
        null,
        null,
        null,
        listOf(reader, pauser(build)),
    )

    private fun assertRefused(expected: String, block: () -> Unit) {
        try {
            block()
            fail("expected a refusal naming \"$expected\"")
        } catch (refused: PatchException) {
            assertTrue(refused.message.orEmpty(), refused.message.orEmpty().contains(expected))
        }
    }
}
