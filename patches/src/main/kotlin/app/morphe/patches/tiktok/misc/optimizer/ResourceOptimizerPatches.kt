/*
 * Adapted from kveld9/kveld-morphe-patches at
 * fcb1768620b8f98a6dd31e801074589ce9a63356 (GPL-3.0).
 * https://github.com/kveld9/kveld-morphe-patches/tree/fcb1768620b8f98a6dd31e801074589ce9a63356
 */
package app.morphe.patches.tiktok.misc.optimizer

import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.decode
import app.morphe.patcher.patch.packageMetadata
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.stringOption
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.diagnostics.BUILD_DETAILS_ASSET
import app.morphe.patches.tiktok.misc.diagnostics.BuildChoice
import app.morphe.patches.tiktok.misc.diagnostics.BuildDetails
import app.morphe.patches.tiktok.misc.diagnostics.buildChoicePatch
import app.morphe.patches.tiktok.misc.diagnostics.buildDetailsPatch
import java.util.Locale

@Suppress("unused")
val p2pRelayBlockerPatch = patch(
    name = "Block P2P video relay",
    description = "Removes the files TikTok uses to pass videos on to other viewers through " +
        "your phone's internet connection. The app gets about 4.5 MB smaller. It's built in while " +
        "patching, so only patching again without it brings them back.",
    default = false,
) {
    category("Performance")
    compatibleWith(*AppCompatibilities.tiktok())
    dependsOn(buildChoicePatch(BuildChoice.P2P))

    execute {
        val nativeFiles = listOf(
            "lib/arm64-v8a/libavmdlp2pv2.so",
            "lib/arm64-v8a/libp2plivevdp.so",
            "lib/arm64-v8a/libbase_live.so",
            "lib/arm64-v8a/libpunch.so",
            "lib/armeabi-v7a/libavmdlp2pv2.so",
            "lib/armeabi-v7a/libp2plivevdp.so",
            "lib/armeabi-v7a/libbase_live.so",
            "lib/armeabi-v7a/libpunch.so",
        )
        val result = stripVerifiedResources(
            resourceFile("."),
            "P2P Relay Blocker",
            emptyList(),
            nativeFiles,
            p2pRelayProfiles,
            resolveStandaloneFile = { path -> resourceFile(path) },
            versionName = packageMetadata.versionName,
        )
        BuildDetails.stripped(resourceFile(BUILD_DETAILS_ASSET), BuildChoice.P2P, result)
        result.report("P2P Relay Blocker")
    }
}

@Suppress("unused")
val coreAssetDebloatPatch = patch(
    name = "Remove content credential and card scanner assets",
    description = "Removes TikTok's payment card scanner and content credential files, saving " +
        "about 3.5 MB of storage. Anything in TikTok that needs them may stop working. Only " +
        "patching again without it brings them back.",
    default = false,
) {
    category("Performance")
    compatibleWith(*AppCompatibilities.tiktok())
    // The guard keeps the content credential service from loading the emptied C2PA library
    // when a comment reply opens the photo picker (#211).
    dependsOn(buildChoicePatch(BuildChoice.CORE), c2paInitGuardPatch)

    execute {
        // Only libraries nothing else in the APK links against. An emptied .so that another
        // library names in its DT_NEEDED list fails that library's dlopen ("file offset >=
        // file size: 0 >= 0"), and TikTok's Librarian turns that into an uncaught error.
        // libbytemonitor is needed by libbytebench, which the whole video editor stack loads,
        // so emptying it killed the app the moment the Create tab opened (S22, 2026-09-17);
        // libprofiler is needed by the crash handler's npth_ref_monitor and reschecker. Both stay.
        // So do Pitaya (its feature dex, its libraries and the Python runtime it loads) and the
        // live cast feature dex: every lib/*/libdex_*.so is injected at start-up, and an empty one
        // left TikTok's own strings in English on a Spanish phone (#125).
        val nativeFiles = listOf(
            "lib/arm64-v8a/libtt_c2pa_sdk.so",
            "lib/arm64-v8a/libtt_c2pa_sdk_d.so",
            "lib/armeabi-v7a/libtt_c2pa_sdk.so",
            "lib/armeabi-v7a/libtt_c2pa_sdk_d.so",
            "lib/arm64-v8a/libartlog_monitor.so",
            "lib/armeabi-v7a/libartlog_monitor.so",
        )
        decode("assets/microblink")
        val result = stripVerifiedResources(
            resourceFile("."),
            "Core Asset De-bloat",
            listOf("assets/microblink"),
            nativeFiles,
            coreAssetProfiles,
            resolveStandaloneFile = { path -> resourceFile(path) },
            versionName = packageMetadata.versionName,
        )
        BuildDetails.stripped(resourceFile(BUILD_DETAILS_ASSET), BuildChoice.CORE, result)
        result.report("Core Asset De-bloat")
    }
}

@Suppress("unused")
val languagePackPurgerPatch = patch(
    name = "Remove unused language packs",
    description = "Removes the app languages you don't list in this patch's options, saving " +
        "up to about 26 MB of storage. English is always kept. With no list it keeps them all. " +
        "Only patching again brings removed ones back.",
    default = false,
) {
    category("Performance")
    compatibleWith(*AppCompatibilities.tiktok())
    dependsOn(buildChoicePatch(BuildChoice.LANGUAGES))
    val targetLocales by stringOption(
        key = "locales",
        title = "Languages to keep",
        description = "The languages to keep, as short codes separated by commas, like en, es, " +
            "pt, fr or de. Type all to keep every language. English is always kept.",
        // Keep native translations unless the user chooses which languages to remove (#67).
        default = "all",
        required = false,
    )

    execute {
        decode("assets/strings#lang_*")
        val result = stripVerifiedLanguagePacks(resourceFile("."), targetLocales, languageInventories)
        if (result.retainedLocales == null) {
            // Build details keep "unverified": nothing here was checked against a reviewed APK.
            println("[Language Pack Purger] Kept every language pack. This APK's set isn't a reviewed one, so none could be removed.")
        } else {
            BuildDetails.languages(resourceFile(BUILD_DETAILS_ASSET), result)
            if (result.missingLocales.isNotEmpty()) {
                println(
                    "[Language Pack Purger] This TikTok has no pack for " +
                        "${result.missingLocales.sorted().joinToString()}, so there was nothing to keep for it.",
                )
            }
            if (result.files == 0) {
                println("[Language Pack Purger] Kept every reviewed language pack.")
            } else {
                result.report("Language Pack Purger")
            }
        }
    }
}

@Suppress("unused")
val studioCreationDebloatPatch = patch(
    name = "Remove creation tools",
    description = "Removes two effects engine libraries TikTok doesn't load for the camera, effects, " +
        "Retouch or the video editor, saving about 45 MB. Those all keep working. If a creation " +
        "tool ever closes TikTok, repatch without this one.",
    default = false,
) {
    category("Performance")
    compatibleWith(*AppCompatibilities.tiktok())
    dependsOn(buildChoicePatch(BuildChoice.CREATION))

    execute {
        // The face model in assets/model/ttfacemodel stays on every build (#285). Emptied, it left
        // face effects and Beauty unable to find a face while the camera and the rest of the
        // effects kept working, and it is under 1 MB of the strip. libEffectCreatorJni stays
        // too (see studioNativeFiles).
        val result = stripVerifiedResources(
            resourceFile("."),
            "Studio & Creation De-bloat",
            emptyList(),
            studioNativeFiles,
            studioAssetProfiles,
            resolveStandaloneFile = { path -> resourceFile(path) },
            versionName = packageMetadata.versionName,
        )
        BuildDetails.stripped(resourceFile(BUILD_DETAILS_ASSET), BuildChoice.CREATION, result)
        result.report("Studio & Creation De-bloat")
    }
}

@Suppress("unused")
val liveStreamSuiteOptimizerPatch = patch(
    name = "Remove LIVE extras",
    description = "Removes the script for games inside LIVEs and turns off animated gift effects. " +
        "It saves very little space. The catch: LIVE games and animated gifts may stop working. " +
        "Co-hosting, joining a LIVE as a guest, invitations and battle scores aren't touched.",
    default = false,
) {
    category("Performance")
    compatibleWith(*AppCompatibilities.tiktok())
    dependsOn(buildChoicePatch(BuildChoice.LIVE), liveGiftEffectOptimizerPatch)

    execute {
        decode(*liveAssetDirectories.toTypedArray())
        val result = stripVerifiedResources(
            resourceFile("."),
            "LIVE Stream Suite Optimizer",
            liveAssetDirectories,
            emptyList(),
            liveAssetProfiles,
            resolveStandaloneFile = { path -> resourceFile(path) },
            versionName = packageMetadata.versionName,
        )
        BuildDetails.stripped(resourceFile(BUILD_DETAILS_ASSET), BuildChoice.LIVE, result)
        result.report("LIVE Stream Suite Optimizer")
    }
}

@Suppress("unused")
val voiceToolsDebloatPatch = patch(
    name = "Remove voice tools",
    description = "Removes TikTok's speech recognition files, saving about 1 MB of storage. The " +
        "catch: voice search, naming a song by listening, talking to TikTok's AI assistant and " +
        "TikTok's music check on videos you post all stop working. Only patching again without it " +
        "brings them back.",
    default = false,
) {
    category("Performance")
    compatibleWith(*AppCompatibilities.tiktok())
    // The guard keeps TikTok's speech engine from loading the emptied libraries the first time
    // anything asks for it (#213).
    dependsOn(buildDetailsPatch, speechEngineGuardPatch)

    execute {
        // The four libraries need only each other and libaudio_fingerprint_sdk, which stays, and
        // nothing else in the APK names them in its DT_NEEDED list.
        val nativeFiles = listOf(
            "lib/arm64-v8a/libspeechengine.so",
            "lib/arm64-v8a/libspeechepg.so",
            "lib/arm64-v8a/libspeechsdk.so",
            "lib/arm64-v8a/libspeechspg.so",
            "lib/armeabi-v7a/libspeechengine.so",
            "lib/armeabi-v7a/libspeechepg.so",
            "lib/armeabi-v7a/libspeechsdk.so",
            "lib/armeabi-v7a/libspeechspg.so",
        )
        val result = stripVerifiedResources(
            resourceFile("."),
            "Voice Tools De-bloat",
            emptyList(),
            nativeFiles,
            voiceToolsProfiles,
            resolveStandaloneFile = { path -> resourceFile(path) },
            versionName = packageMetadata.versionName,
        )
        result.report("Voice Tools De-bloat")
        BuildDetails.applied(resourceFile(BUILD_DETAILS_ASSET), "voiceToolsDebloat")
    }
}

// The camera feature dex stays, like every lib/*/libdex_*.so: TikTok injects them all at
// start-up, and an empty one left its own strings in English on a Spanish phone (#125).
// libEffectCreatorJni stays too: All effects builds the effect editor context on open, and with
// the library empty its static init threw UnsatisfiedLinkError and closed TikTok (#285). Nothing
// links these two, and neither needs the other or libEffectCreatorJni.
internal val studioNativeFiles = listOf(
    "lib/arm64-v8a/libeffect_plugin.so",
    "lib/arm64-v8a/libttvesdk_plugin.so",
    "lib/armeabi-v7a/libeffect_plugin.so",
    "lib/armeabi-v7a/libttvesdk_plugin.so",
)

// Only the script for games inside LIVEs is emptied. liblink_mic_sdk stays: every LIVE room loads
// it for guest calls, and with the library empty MoltenFfiLinkMicSdk's static init threw
// LibrarianUnsatisfiedLinkError, so friends' invitations, co-hosting and joining as a guest
// stopped working (#382, #132). The LIVE match templates stay too: they draw the battle score bar
// and the guest names (#107).
internal val liveAssetDirectories = listOf("assets/native_runtime_server/game")

private fun StripSummary.report(patchName: String) {
    if (files == 0) {
        println("[$patchName] This build ships none of the reviewed files, so there was nothing to empty.")
    } else if (alreadyStripped) {
        println("[$patchName] The reviewed target set was already empty.")
    } else {
        val mebibytes = String.format(Locale.US, "%.2f", bytes.toDouble() / (1024.0 * 1024.0))
        println("[$patchName] Emptied $files reviewed files ($mebibytes MiB unpacked).")
    }
}

private fun file(path: String, sha256: String) = ResourceFileContract(path, sha256)

// One reviewed path set per strip for the declared build, read off its universal APK and its
// split bundle. The C2PA, log monitor, speech and LIVE game files are rebuilt from one TikTok
// build to the next, so a strip refuses any other build's files ("no reviewed path set matched"),
// and a build the bundle moves to needs its own sets read off its fixtures.
//
// 48.0.4 is the Play build (com.ss.android.ugc.trill, versionCode 480004), and it is a far
// smaller build than the APKMirror universal APKs these sets were read off before: it ships
// arm64-v8a alone and carries none of the dynamic-feature libraries the APKMirror build bundles.
// Read off the universal APK and its 16-split bundle on 2026-11-29, it carries:
//   - the main C2PA library and the log monitor, arm64 only, byte for byte the files the
//     APKMirror universal APK carries;
//   - the LIVE game core script, byte for byte the same file;
//   - the speech engine and SDK, arm64 only, byte for byte the same files;
//   - no Microblink card scanner, no C2PA debug library, no effect or ttvesdk plugin, no speech
//     epg or spg, and no P2P relay library at all. df_ship (libEffectCreatorJni), df_live_p2p
//     (libbase_live) and df_player (libavmdlp2pv2) are dynamic features Play delivers on demand,
//     so the build ships none of them. Its dex still names libEffectCreatorJni and
//     libttvesdk_plugin; libbase_live appears nowhere in it.
// The universal APK and the merged bundle differ in their dex (the bundle's classes16 to
// classes31 come from the df_a_dex split), but every file these sets name is byte for byte the
// same in both, so one set describes both shapes.
private const val REVIEWED_BUILD = "48.0.4"

private val c2paArm64Files = listOf(
    file("lib/arm64-v8a/libtt_c2pa_sdk.so", "4b4b8e8435f9d1786b5e54c13690ca7b728bd976abd10c3ccf67a257fcd9b763"),
)

// The Play build carries the log monitor at arm64 only, and the same bytes the APKMirror
// universal APK carries.
private val monitorFiles = listOf(
    file("lib/arm64-v8a/libartlog_monitor.so", "f32e19f982cfc498608d77970d66763a7d08116628fa629cea4416ebb7cec569"),
)

private val coreAssets = ResourceProfile(
    "TikTok $REVIEWED_BUILD",
    c2paArm64Files + monitorFiles,
)

internal val coreAssetProfiles = listOf(coreAssets)

// The Play build ships neither effect plugin, so the strip has nothing to empty here. The empty
// set names the build it describes, so another build's plugins can't match it.
internal val studioAssetProfiles = listOf(
    ResourceProfile("TikTok $REVIEWED_BUILD", emptyList(), REVIEWED_BUILD),
)

internal val liveAssetProfiles = listOf(
    // The universal APK and the split bundle carry this file byte for byte.
    ResourceProfile(
        "TikTok $REVIEWED_BUILD",
        listOf(
            file("assets/native_runtime_server/game/scripts/ttmg-core.js.zip", "d0a261fd733fe4d4f2de126d3b2a1eda8814da86b37638393a3484e845ad9560"),
        ),
    ),
)

// The Play build ships none of the relay: libavmdlp2pv2 is df_player's library, libbase_live is
// df_live_p2p's, and Play delivers both features on demand. The empty set names the build it
// describes, so another build's relay files can't match it and be emptied unreviewed.
internal val p2pRelayProfiles = listOf(
    ResourceProfile("TikTok $REVIEWED_BUILD", emptyList(), REVIEWED_BUILD),
)

private val voiceTools = ResourceProfile(
    "TikTok $REVIEWED_BUILD",
    listOf(
        file("lib/arm64-v8a/libspeechengine.so", "66cdc8ec913a42e2e1c63531daff727a8bb09daf2a26f73dc6c1fd78c4c97a5e"),
        file("lib/arm64-v8a/libspeechsdk.so", "6077aa66c8ae0f05f7dd9cdd231c7b5b37173a8820033aa488483ab74c4a8839"),
    ),
)

internal val voiceToolsProfiles = listOf(voiceTools)

internal val languageInventories = listOf(
    // The full TikTok language set: 207 files in 64 directories, read off the APKMirror universal
    // APK. No declared fixture carries it any more, but BuildDetails.nativeLocales is this union,
    // so it stays: a build that ships a language has to be able to keep it.
    LanguageInventoryContract(
        directories = setOf(
            "af", "ar", "az", "bg", "bn", "ca", "ceb", "cs", "da", "de", "el", "en", "es", "et", "fa", "fi",
            "fil", "fr", "ga", "gu", "he", "hi", "hr", "hu", "id", "in", "is", "it", "iw", "ja", "jv", "kk",
            "km", "kn", "ko", "lt", "lv", "ml", "mr", "ms", "my", "nb", "nl", "or", "pa", "pl", "pt", "ro",
            "ru", "sk", "sl", "sq", "sv", "sw", "ta", "te", "th", "tr", "uk", "ur", "uz", "vi", "zh", "zu",
        ),
        pathManifestSha256 = "38f412319f00a31a025e03095ea9bf4266b412c2322d2a6b0b4a031a073b0c08",
        contentManifestSha256 = setOf("995ded8d753e68622a9bdf5d1960a25d039816eb65198bf048c30551a3944c57"),
    ),
    // The Play build (com.ss.android.ugc.trill, versionCode 480004): 9 files in one directory.
    // Play delivers language splits per device, and the captured bundle carries only the English
    // fallback split (com.ss.android.ugc.trill.config.en.apk), so the universal APK and the merged
    // bundle both hold en alone. Read off both on 2026-11-29.
    LanguageInventoryContract(
        directories = setOf("en"),
        pathManifestSha256 = "0a3f14201f34b457c0a83b5cddb440871a6c7d70eadc89544f6273339a639274",
        contentManifestSha256 = setOf("dfa2a4996c45f0826108464a8f1d844de041303261835efc76117f81f8491473"),
    ),
)
