// The way of finding Pinterest's list classes follows HushPinterest (GPL-3.0):
// https://github.com/SysAdminDoc/HushPinterest
package app.pinshuffle.patches

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.string
import org.w3c.dom.Element

private const val SHUFFLE = "Lapp/pinshuffle/extension/Shuffle;"
private const val PROVIDER = "app.pinshuffle.extension.ShuffleProvider"
private const val LIST = "Ljava/util/List;"

private val PINTEREST = Compatibility(
    name = "Pinterest",
    packageName = "com.pinterest",
    apkFileType = ApkFileType.APK,
    appIconColor = 0xE60023,
    targets = listOf(AppTarget(version = "14.47.0")),
)

// The three classes Pinterest puts a page of pins into. Their names change in every
// version, but the text their toString() prints does not.
private fun describedBy(text: String) = Fingerprint(
    name = "toString",
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
    filters = listOf(string(text)),
)

// Starts the extension when the app opens, without touching Pinterest's own code.
private val startShufflePatch = resourcePatch {
    execute {
        document("AndroidManifest.xml").use { document ->
            val application = document.getElementsByTagName("application").item(0) as? Element
                ?: throw PatchException("AndroidManifest.xml has no application element")
            val packageName = document.documentElement.getAttribute("package")
            application.appendChild(
                document.createElement("provider").apply {
                    setAttribute("android:name", PROVIDER)
                    setAttribute("android:authorities", "$packageName.pinshuffle")
                    setAttribute("android:exported", "false")
                },
            )
        }
    }
}

@Suppress("unused")
val shuffleBoardPinsPatch = bytecodePatch(
    name = "Shuffle board pins",
    description = "Adds a Shuffle button to boards. Tap for a new random order, hold to go back to normal.",
    default = true,
) {
    compatibleWith(PINTEREST)
    dependsOn(startShufflePatch)
    extendWith("extensions/extension.mpe")

    execute {
        var hooked = 0
        listOf(", _items count:", "PagedResponse(bookmark=", "ModelListWithBookmark(models=").forEach { text ->
            val toString = describedBy(text).methodOrNull ?: return@forEach
            mutableClassDefBy(toString.definingClass).methods
                .filter { method ->
                    method.name == "<init>" && method.implementation != null &&
                        method.parameterTypes.count { it.toString() == LIST } == 1
                }
                .forEach { constructor ->
                    val types = constructor.parameterTypes.map { it.toString() }
                    // p0 is the object itself; long and double parameters take two registers.
                    val register = 1 + types.take(types.indexOf(LIST))
                        .sumOf { if (it == "J" || it == "D") 2 as Int else 1 }
                    constructor.addInstructions(
                        0,
                        """
                            invoke-static/range { p$register .. p$register }, $SHUFFLE->filter($LIST)$LIST
                            move-result-object p$register
                        """,
                    )
                    hooked++
                }
        }
        if (hooked == 0) throw PatchException("Could not find where Pinterest keeps its lists of pins")
    }
}
