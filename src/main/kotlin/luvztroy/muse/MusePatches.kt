package luvztroy.muse

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.Match
import app.morphe.patcher.PackageMetadata
import app.morphe.patcher.anyInstruction
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.*
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.string
import app.morphe.patcher.util.matchSingle
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.returnEarly
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patcher.util.proxy.mutableTypes.encodedValue.MutableEncodedValue.Companion.toMutable
import app.morphe.patcher.resource.ResourceType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction30t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22t
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference
import com.android.tools.smali.dexlib2.immutable.value.ImmutableStringEncodedValue
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22x
import org.w3c.dom.Element

private const val ORIGINAL = "com.facebook.aura"
private const val DEFAULT_PACKAGE = "com.facebook.aura.mcdebug"
private const val DEFAULT_APP_NAME = "Muse"
// Android package segments must start with a letter, so a natural second-clone
// name like com.facebook.aura.2 is not a valid package. Normalize instead of
// rejecting: a trailing numeric segment becomes clone<N>
// (com.facebook.aura.2 -> com.facebook.aura.clone2) and any other
// digit-starting segment gets a c prefix.
private fun normalizePackage(value: String): String {
    val segments = value.split(".")
    return segments.mapIndexed { index, segment ->
        when {
            segment.isEmpty() || segment[0].isLetter() -> segment
            index == segments.lastIndex && segment.all { it.isDigit() } -> "clone$segment"
            else -> "c$segment"
        }
    }.joinToString(".")
}
private val packageNameOption = stringOption(
    key = "packageName", default = DEFAULT_PACKAGE, title = "Package name",
    description = "Unique app ID, different from com.facebook.aura. " +
        "A trailing number is normalized, e.g. com.facebook.aura.2 installs as com.facebook.aura.clone2.",
    required = true,
    validator = { value -> value != null && value.length <= 160 &&
        normalizePackage(value) != ORIGINAL &&
        Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+").matches(normalizePackage(value)) }
)
private val appNameOption = stringOption(
    key = "appName", default = DEFAULT_APP_NAME, title = "App name",
    description = "Name shown in the launcher and share menu.",
    required = true,
    validator = { value -> value != null && value.isNotBlank() && value.length <= 80 &&
        value == value.trim() && value.none { it.code < 32 || it.code == 127 } }
)
private val clonePackage get() = normalizePackage(packageNameOption.value!!)
private val cloneAppName get() = appNameOption.value!!
private const val ANDROID = "http://schemas.android.com/apk/res/android"
private object Assets
private fun asset(path: String) = Assets::class.java.classLoader!!.getResourceAsStream("muse/$path")
    ?: throw PatchException("Missing bundle resource: $path")
private val identityKeys by lazy {
    asset("identity-map.tsv").bufferedReader().useLines { lines ->
        lines.filter { it.isNotBlank() }.map { it.substringBefore('\t') }.toSet()
    }
}
private fun identity(value: String?): String? =
    if (value in identityKeys) clonePackage + value!!.removePrefix(ORIGINAL) else null
private fun Method.id() = name + "(" + parameterTypes.joinToString("") + ")" + returnType
private fun requireInput(metadata: PackageMetadata, allowV21: Boolean = false) {
    if (metadata.packageName != ORIGINAL || !(
        allowV21 && (
        metadata.versionName == "21.0.0.9.138" && metadata.versionCode == "1062601612" ||
        metadata.versionName == "21.0.0.28.138" && metadata.versionCode == "1062601821") ||
        metadata.versionName == "13.0.0.4.159" && metadata.versionCode == "1061801514" ||
        metadata.versionName == "14.0.0.4.149" && metadata.versionCode == "1061901406" ||
        metadata.versionName == "15.0.0.3.156" && metadata.versionCode == "1062001464" ||
        metadata.versionName == "15.0.0.9.156" && metadata.versionCode == "1062001524" ||
        metadata.versionName == "16.0.0.2.159" && metadata.versionCode == "1062101702" ||
        metadata.versionName == "18.0.0.14.161" && metadata.versionCode == "1062301956" ||
        metadata.versionName == "19.0.0.18.147" && metadata.versionCode == "1062401822" ||
        metadata.versionName == "20.0.0.10.143" && metadata.versionCode == "1062501698"
    )) {
        throw PatchException("Requires a supported original Muse APK.")
    }
}
private val museCompatibility = Compatibility(
    packageName = ORIGINAL, name = "Muse", apkFileType = ApkFileType.APK_REQUIRED,
    targets = listOf(
        AppTarget(version = "13.0.0.4.159", versionCode = 1061801514, minSdk = 29),
        AppTarget(version = "14.0.0.4.149", versionCode = 1061901406, minSdk = 29),
        AppTarget(version = "15.0.0.3.156", versionCode = 1062001464, minSdk = 29),
        AppTarget(version = "15.0.0.9.156", versionCode = 1062001524, minSdk = 29),
        AppTarget(version = "16.0.0.2.159", versionCode = 1062101702, minSdk = 29),
        AppTarget(version = "18.0.0.14.161", versionCode = 1062301956, minSdk = 29),
        AppTarget(version = "19.0.0.18.147", versionCode = 1062401822, minSdk = 29),
        AppTarget(version = "20.0.0.10.143", versionCode = 1062501698, minSdk = 29)
    )
)
// v21 renamed/obfuscated the internal names the other patches rely on
// (HatchUtil, MC Debug screen, header button are gone), so only patches
// whose hooks survive claim v21: auto-accept (permissions repository)
// and copy crash log (AuraApplication.onCreate, verified present in
// 21.0.0.28.138 dex; no attachBaseContext override there, so the
// onCreate fallback installs it). The rest stay capped at v20.
private val autoApproveCompatibility = Compatibility(
    packageName = ORIGINAL, name = "Muse", apkFileType = ApkFileType.APK_REQUIRED,
    targets = museCompatibility.targets +
        AppTarget(version = "21.0.0.9.138", versionCode = 1062601612, minSdk = 29) +
        AppTarget(version = "21.0.0.28.138", versionCode = 1062601821, minSdk = 29)
)
private val longPressCompatibility20 = Compatibility(
    packageName = ORIGINAL, name = "Muse", apkFileType = ApkFileType.APK_REQUIRED,
    targets = listOf(AppTarget(version = "20.0.0.10.143", versionCode = 1062501698, minSdk = 29))
)

// Per-version behavior differences that fingerprints cannot express. New
// versions fall through to the modern (18/19) behavior, so adding a target
// only needs a requireInput/Compatibility entry unless behavior changes.
private data class Behavior(
    val serviceOnlyTrust: Boolean = false,
    val atomicSetters: Boolean = true,
    val providerContextExtra: Boolean = false,
    val providerSelfExtra: Boolean = false,
    val ownAppExtra: Boolean = false,
    val gateVariant: String = "field",
    val whatsappVariant: String = "modern",
    val jsonGroup: String = "jsonhooks19",
    val expectedFields: Int = 5
)
private fun behaviorFor(versionName: String?) = when (versionName) {
    "13.0.0.4.159" -> Behavior(providerSelfExtra = true, ownAppExtra = true,
        jsonGroup = "jsonhooks", expectedFields = 3)
    "14.0.0.4.149" -> Behavior(providerContextExtra = true,
        gateVariant = "containsFallthrough", whatsappVariant = "legacy",
        jsonGroup = "jsonhooks14", expectedFields = 3)
    "15.0.0.3.156" -> Behavior(atomicSetters = false,
        gateVariant = "containsTarget", whatsappVariant = "legacy",
        jsonGroup = "jsonhooks15", expectedFields = 4)
    "15.0.0.9.156" -> Behavior(atomicSetters = false,
        gateVariant = "containsTarget", whatsappVariant = "legacy",
        jsonGroup = "jsonhooks15_9", expectedFields = 4)
    "16.0.0.2.159" -> Behavior(serviceOnlyTrust = true,
        jsonGroup = "jsonhooks16", expectedFields = 4)
    "18.0.0.14.161" -> Behavior(jsonGroup = "jsonhooks18")
    "20.0.0.10.143" -> Behavior(jsonGroup = "jsonhooks20", expectedFields = 6)
    else -> Behavior()
}

// Fingerprints: stable signatures, strings and framework references only.
// Obfuscated class/method names are never declared.
private object McDebugFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/utils/HatchUtil;",
    name = "isInternalSettingsEnabled",
    returnType = "Z",
    parameters = emptyList()
)
private object ServiceTrustFingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf("Landroid/content/Context;", "Ljava/lang/String;"),
    isStatic = true,
    strings = listOf("com.facebook.services", "com.facebook.services.dev")
)
private object TrustCheckFingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf("Landroid/content/Context;", "I", "I"),
    isStatic = true
)
private object ProviderTrustFingerprint : Fingerprint(
    returnType = "Landroid/content/ContentProviderClient;",
    parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
    filters = listOf(
        methodCall(
            definingClass = "Landroid/content/ContentResolver;",
            name = "acquireUnstableContentProviderClient"
        )
    )
)
private object BroadcastTrustAFingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf(
        "Landroid/content/Context;",
        "Landroid/content/pm/ApplicationInfo;",
        "Landroid/content/pm/ApplicationInfo;",
        "L"
    ),
    isStatic = true,
    custom = { method, classDef -> method.parameterTypes[3].toString() == classDef.type }
)
private object BroadcastTrustBFingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf(
        "Landroid/content/Context;",
        "Landroid/content/pm/ApplicationInfo;",
        "L"
    ),
    isStatic = true,
    custom = { method, classDef -> method.parameterTypes[2].toString() == classDef.type }
)
private object AtomicTrustFingerprint : Fingerprint(
    superclass = "Landroid/content/ContentProvider;",
    returnType = "Z",
    parameters = listOf("Landroid/content/Context;", "L"),
    isStatic = true,
    custom = { _, classDef ->
        classDef.fields.any { it.type == "Ljava/util/concurrent/atomic/AtomicBoolean;" }
    }
)
private object OwnAppCallerFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("Landroid/content/Context;", "L", "L"),
    isStatic = true,
    custom = { method, classDef -> method.parameterTypes[2].toString() == classDef.type }
)
private object GateFingerprint : Fingerprint(
    returnType = "Ljava/util/ArrayList;",
    parameters = listOf(
        "Landroid/content/Context;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Ljava/util/Set;",
        "L"
    ),
    filters = listOf(
        anyInstruction(
            string("permission_check"),
            methodCall(
                definingClass = "Landroid/os/BaseBundle;",
                name = "containsKey"
            )
        )
    )
)
private object WhatsAppFingerprint : Fingerprint(
    name = "readWhatsAppAccount",
    parameters = listOf("Landroid/content/Context;"),
    strings = listOf("com.whatsapp")
)
private object JsonMenuItemFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/settings/internal/mcdebug/AuraMCDebugScreenKt\$OptionsMenu\$1\$1\$1;",
    name = "invoke",
    returnType = "V",
    parameters = listOf("Lcom/facebook/aura/vds/compose/contextmenu/AuraContextMenuItem;")
)
private object JsonMenuFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/settings/internal/mcdebug/AuraMCDebugScreenKt\$OptionsMenu\$1\$2;",
    name = "invoke",
    returnType = "L",
    parameters = listOf("L", "I")
)
private object HeaderButtonFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/header/view/HatchHeaderLeadingButtonKt;",
    name = "HatchHeaderLeadingButton",
    returnType = "V",
    parameters = listOf(
        "Lcom/facebook/aura/header/view/HeaderLeadingButton;",
        "Lkotlin/jvm/functions/Function0;",
        "L", "Z", "L", "I", "I"
    )
)
// v20 surface method: 15 params, composer scope is parameter 11.
private object IconSurfaceFingerprint20 : Fingerprint(
    definingClass = "Lcom/facebook/aura/vds/compose/button/AuraElevatedButtonKt;",
    name = "AuraElevatedIconSurface-FPnaZWo",
    returnType = "V",
    parameters = listOf(
        "L", "Ljava/lang/String;", "Lkotlin/jvm/functions/Function0;",
        "L", "Z", "F",
        "Lcom/facebook/aura/vds/compose/icons/AuraIconSize;",
        "L", "L", "Z", "F", "L", "I", "I", "I"
    )
)
private object ApplicationFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/app/AuraApplication;",
    name = "attachBaseContext",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;")
)
private object ApplicationOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/app/AuraApplication;",
    name = "onCreate",
    returnType = "V",
    parameters = emptyList()
)
private object PermissionsRepositoryStartFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/aura/gateway/HatchAgentPermissionsRepository;",
    name = "start",
    returnType = "V",
    parameters = emptyList()
)
// v21: repository method names are obfuscated (start -> A0B, only called
// internally), so hook the constructor instead; install() rebinds on
// every new instance and the watcher tolerates early polls.
private object PermissionsRepositoryInitFingerprint21 : Fingerprint(
    definingClass = "Lcom/facebook/aura/gateway/HatchAgentPermissionsRepository;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("L")
)

private object Resolved {
    lateinit var behavior: Behavior
    var mcDebug: Match? = null
    var serviceTrust: Match? = null
    var trustCheck: Match? = null
    var providerTrust: Match? = null
    var broadcastA: Match? = null
    var broadcastB: Match? = null
    var atomicTrust: Match? = null
    var ownAppCaller: Match? = null
    var gate: Match? = null
    var whatsApp: Match? = null
    var trustClassTypes: Set<String> = emptySet()
}

private fun BytecodePatchContext.method(type: String, id: String): MutableMethod =
    mutableClassDefBy(type).methods.singleOrNull { it.id() == id }
        ?: throw PatchException("Expected exactly one $type->$id; unsupported build")
private fun ref(instruction: Any): String? =
    ((instruction as? ReferenceInstruction)?.reference)?.toString()

private val validateMuse = bytecodePatch {
    execute {
        requireInput(packageMetadata)
        val behavior = behaviorFor(packageMetadata.versionName)
        Resolved.behavior = behavior
        Resolved.mcDebug = McDebugFingerprint.matchSingle()
        Resolved.serviceTrust = ServiceTrustFingerprint.matchSingle()
        JsonMenuItemFingerprint.matchSingle()
        JsonMenuFingerprint.matchSingle()
        if (!behavior.serviceOnlyTrust) {
            Resolved.trustCheck = TrustCheckFingerprint.matchSingle()
            Resolved.providerTrust = ProviderTrustFingerprint.matchSingle()
            Resolved.broadcastA = BroadcastTrustAFingerprint.matchSingle()
            Resolved.broadcastB = BroadcastTrustBFingerprint.matchSingle()
            Resolved.atomicTrust = AtomicTrustFingerprint.matchSingle()
            Resolved.ownAppCaller = OwnAppCallerFingerprint.matchSingle()
            Resolved.gate = GateFingerprint.matchSingle()
            Resolved.whatsApp = WhatsAppFingerprint.matchSingle()
            Resolved.trustClassTypes = setOf(
                Resolved.trustCheck!!.originalClassDef.type,
                Resolved.serviceTrust!!.originalClassDef.type,
                Resolved.providerTrust!!.originalClassDef.type,
                Resolved.broadcastA!!.originalClassDef.type,
                Resolved.broadcastB!!.originalClassDef.type,
                Resolved.atomicTrust!!.originalClassDef.type,
                Resolved.ownAppCaller!!.originalClassDef.type,
                Resolved.gate!!.originalClassDef.type
            )
            println(
                "Resolved trust targets: " +
                    Resolved.trustClassTypes.sorted().joinToString(", ")
            )
        }
    }
}

private fun Element.replaceIdentityAttributes() {
    for (i in 0 until attributes.length) {
        val attr = attributes.item(i)
        identity(attr.nodeValue)?.let { attr.nodeValue = it }
    }
}
private val cloneResources = resourcePatch {
    dependsOn(validateMuse)
    execute {
        requireInput(packageMetadata)
        document("AndroidManifest.xml").use { doc ->
            val manifest = doc.documentElement
            if (manifest.getAttribute("package") != ORIGINAL) throw PatchException("Input is already renamed")
            val nodes = doc.getElementsByTagName("*")
            for (i in 0 until nodes.length) (nodes.item(i) as Element).replaceIdentityAttributes()
            manifest.setAttribute("package", clonePackage)

            manifest.removeAttributeNS(ANDROID, "requiredSplitTypes")
            manifest.removeAttributeNS(ANDROID, "splitTypes")
            manifest.setAttributeNS(ANDROID, "android:isSplitRequired", "false")
            val app = doc.getElementsByTagName("application").item(0) as Element
            app.setAttributeNS(ANDROID, "android:label", cloneAppName)
            app.removeAttributeNS(ANDROID, "requiredSplitTypes")
            app.removeAttributeNS(ANDROID, "splitTypes")
            app.setAttributeNS(ANDROID, "android:isSplitRequired", "false")
            val metadata = doc.getElementsByTagName("meta-data")
            for (i in metadata.length - 1 downTo 0) {
                val node = metadata.item(i) as Element
                val name = node.getAttributeNS(ANDROID, "name")
                if (name.startsWith("com.android.stamp.") || name.startsWith("com.android.vending.splits") || name == "com.android.vending.derived.apk.id") {
                    node.parentNode.removeChild(node)
                }
            }
        }
        var accountTypes = 0
        decode("res/xml").filter { it.endsWith(".xml") }.forEach { path ->
            document(path).use { doc ->
                val nodes = doc.getElementsByTagName("*")
                for (i in 0 until nodes.length) {
                    val e = nodes.item(i) as Element
                    if (e.getAttributeNS(ANDROID, "accountType") == "$ORIGINAL.accesslibrary") accountTypes++
                    e.replaceIdentityAttributes()
                }
            }
        }
        if (accountTypes != 1) throw PatchException("Expected one account-authenticator, got $accountTypes")
        var labels = 0
        // Share-target label string moved: 0x7f120006 on 19 and earlier,
        // 0x7f120001 on 20 ("Ask Muse" in both; ids shift between builds).
        val labelId = if (packageMetadata.versionName == "20.0.0.10.143") 0x7f120001L else 0x7f120006L
        decode("res/values*/strings.xml").forEach { path ->
            document(path).use { doc ->
                val strings = doc.getElementsByTagName("string")
                for (i in 0 until strings.length) {
                    val e = strings.item(i) as Element
                    if (resourceIds.getOrNull(ResourceType.STRING, e.getAttribute("name")) == labelId) {
                        e.textContent = cloneAppName
                        labels++
                    }
                }
            }
        }
        if (labels == 0) throw PatchException("Share-target label resource 0x${labelId.toString(16)} not found")
        listOf("stamp-cert-sha256", "META-INF/code_transparency_signed.jwt",
            "assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm").forEach { delete(it) }
        println("Updated account type and $labels labels.")
    }
}

val museLocalTrust = buildMuseLocalTrust()

val museClone = bytecodePatch(
    name = "Side-by-side clone",
    description = "Change package and app name; fix standalone install.",
    default = true
) {
    compatibleWith(museCompatibility)
    dependsOn(museLocalTrust)
    packageNameOption()
    appNameOption()
    dependsOn(cloneResources)
    execute {
        var strings = 0
        var fields = 0
        classDefForEach { cls ->
            if (cls.type !in Resolved.trustClassTypes) {
                cls.fields.forEach { field ->
                    val value = (field.initialValue as? StringEncodedValue)?.value
                    identity(value)?.let { replacement ->
                        mutableClassDefBy(cls.type).fields.single { it.name == field.name && it.type == field.type }
                            .setInitialValue(ImmutableStringEncodedValue(replacement).toMutable())
                        fields++
                    }
                }
                cls.methods.forEach { m ->
                    m.implementation?.instructions?.forEachIndexed { index, instruction ->
                        val value = ((instruction as? ReferenceInstruction)?.reference as? StringReference)?.string
                        identity(value)?.let { replacement ->
                            val reg = (instruction as OneRegisterInstruction).registerA
                            val newRef = ImmutableStringReference(replacement)
                            val newInstruction = if (instruction.opcode == Opcode.CONST_STRING_JUMBO)
                                BuilderInstruction31c(Opcode.CONST_STRING_JUMBO, reg, newRef)
                            else BuilderInstruction21c(Opcode.CONST_STRING, reg, newRef)
                            method(cls.type, m.id()).implementation!!.replaceInstruction(index, newInstruction)
                            strings++
                        }
                    }
                }
            }
        }
        val expectedFields = Resolved.behavior.expectedFields
        if (fields != expectedFields || strings == 0) throw PatchException("Unexpected identity occurrences: $strings strings, $fields fields")
        println("Changed $strings identity strings and $fields fields.")
    }
}

private fun BytecodePatchContext.replaceBodies(group: String, allowNewMethods: Set<String> = emptySet()) {
    val replacements = asset("$group.dex").buffered().use {
        DexBackedDexFile.fromInputStream(Opcodes.forApi(33), it)
    }
    replacements.classes.forEach { c ->
        val target = mutableClassDefBy(c.type)
        c.methods.forEach { replacement ->
            val old = target.methods.singleOrNull { it.id() == replacement.id() }
            if (old == null) {
                if ("${c.type}->${replacement.id()}" !in allowNewMethods) {
                    throw PatchException("Expected existing method: ${c.type}->${replacement.id()}; unsupported build")
                }
                target.methods.add(replacement.toMutable())
            } else {
                val patched = ImmutableMethod(old.definingClass, old.name, old.parameters, old.returnType,
                    old.accessFlags, old.annotations, old.hiddenApiRestrictions, replacement.implementation).toMutable()
                target.methods.remove(old)
                target.methods.add(patched)
            }
        }
    }
}

// Transplant a framework-only template body onto a fingerprinted method.
private fun BytecodePatchContext.transplantBody(match: Match, templateName: String) {
    val templates = asset("templates.dex").buffered().use {
        DexBackedDexFile.fromInputStream(Opcodes.forApi(33), it)
    }
    val template = templates.classes.flatMap { it.methods }
        .singleOrNull { it.name == templateName }
        ?: throw PatchException("Missing template body: $templateName")
    val target = mutableClassDefBy(match.originalClassDef.type)
    val old = target.methods.singleOrNull { it.id() == match.originalMethod.id() }
        ?: throw PatchException("Missing method: ${match.originalClassDef.type}->${match.originalMethod.id()}")
    val patched = ImmutableMethod(old.definingClass, old.name, old.parameters, old.returnType,
        old.accessFlags, old.annotations, old.hiddenApiRestrictions, template.implementation).toMutable()
    target.methods.remove(old)
    target.methods.add(patched)
}

private fun BytecodePatchContext.classMethod(match: Match, predicate: (Method) -> Boolean): MutableMethod {
    val type = match.originalClassDef.type
    val candidates = mutableClassDefBy(type).methods.filter(predicate)
    return candidates.singleOrNull()
        ?: throw PatchException("Expected exactly one method in $type, got ${candidates.size}")
}

private fun BytecodePatchContext.wireMuse16JsonActions() {
    val screen = method("Lcom/facebook/aura/settings/HatchSettingsScreenKt\$InternalSettingsSection\$1\$1\$1\$1;",
        "invoke(LX/0pL;LX/4KG;I)V")
    val implementation = screen.implementation ?: throw PatchException("Missing Internal Settings callback")
    val callbackLoad = implementation.instructions.indices.single {
        ref(implementation.instructions[it]) == "Lcom/facebook/aura/settings/HatchSettingsScreenKt\$InternalSettingsSection\$1\$1\$1\$1;->\$onInternalSettingsClick:Lkotlin/jvm/functions/Function0;"
    }
    val callbackPass = implementation.instructions.indices.single { index ->
        index > callbackLoad && implementation.instructions[index].opcode == Opcode.MOVE_OBJECT_FROM16 &&
            (implementation.instructions[index] as? TwoRegisterInstruction)?.let { it.registerA == 34 && it.registerB == 0 } == true
    }
    implementation.replaceInstruction(callbackPass, BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 34, 47))
    val activityGetter = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
        "LX/005;", "A0I", listOf("LX/4KG;"), "Landroidx/activity/ComponentActivity;")
    val actionType = "Lcom/facebook/aura/settings/internal/mcdebug/AuraMCDebugJsonBridge\$SettingsAction;"
    val constructor = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(actionType, "<init>",
        listOf("Landroid/content/Context;", "Lkotlin/jvm/functions/Function0;"), "V")
    val injected = listOf(
        com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 49, 0),
        com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, 1, 0, 0, 0, 0, activityGetter),
        BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 48),
        BuilderInstruction21c(Opcode.NEW_INSTANCE, 47,
            com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference(actionType)),
        com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(Opcode.INVOKE_DIRECT_RANGE, 47, 3, constructor)
    )
    injected.forEachIndexed { offset, instruction -> implementation.addInstruction(callbackLoad + 1 + offset, instruction) }
}

val museMcDebug = bytecodePatch(
    name = "Enable MC Debug",
    description = "Enable internal settings.",
    default = true
) {
    compatibleWith(museCompatibility)
    dependsOn(museClone)
    execute { Resolved.mcDebug!!.method.returnEarly(true) }
}

val museCrashClipboard = bytecodePatch(
    name = "Copy crash log",
    description = "Copies the crash log to the clipboard when the app crashes.",
    default = true
) {
    compatibleWith(autoApproveCompatibility)
    extendWith("muse/crashclipboard.dex")
    execute {
        requireInput(packageMetadata, allowV21 = true)
        val installRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            "Lluvztroy/muse/crash/CrashClipboard;", "install",
            listOf("Landroid/content/Context;"), "V")
        val attach = ApplicationFingerprint.matchOrNull()
        if (attach != null) {
            val target = method(attach.originalClassDef.type, attach.originalMethod.id())
            val contextRegister = target.implementation!!.registerCount - 1
            target.implementation!!.addInstruction(0,
                com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE, contextRegister, 1, installRef))
            println("Crash clipboard installed in AuraApplication.attachBaseContext.")
        } else {
            val onCreate = ApplicationOnCreateFingerprint.matchSingle()
            val target = method(onCreate.originalClassDef.type, onCreate.originalMethod.id())
            val thisRegister = target.implementation!!.registerCount - 1
            target.implementation!!.addInstruction(0,
                com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE, thisRegister, 1, installRef))
            println("Crash clipboard installed in AuraApplication.onCreate.")
        }
    }
}

val museAutoApprove = bytecodePatch(
    name = "Auto-accept connection approvals",
    description = "Answer approval cards automatically with the most persistent allow option. Never denies. Per-kind toggles in Settings > Auto-approve approvals.",
    default = true
) {
    compatibleWith(autoApproveCompatibility)
    extendWith("muse/autoapprove.dex")
    execute {
        requireInput(packageMetadata, allowV21 = true)
        val isV21 = packageMetadata.versionName?.startsWith("21.") == true
        val start = if (isV21) PermissionsRepositoryInitFingerprint21.matchSingle()
            else PermissionsRepositoryStartFingerprint.matchSingle()
        val target = method(start.originalClassDef.type, start.originalMethod.id())
        // Constructor params sit after `this`: this = count - 2 on v21,
        // count - 1 for the no-arg start() on older versions.
        val thisRegister = target.implementation!!.registerCount - if (isV21) 2 else 1
        val installRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            "Lluvztroy/muse/autoapprove/AutoApprove;", "install",
            listOf("Ljava/lang/Object;"), "V")
        // v21 hooks <init>: `this` is uninitialized until the super
        // constructor runs, so passing it to install(Object) at index 0
        // is a VerifyError (register v17 Uninitialized This, expected
        // Object; crashed 1.4.4 on device once the repository was
        // actually constructed). Insert before the final return-void
        // instead, when the repository is fully constructed.
        val insertIndex = if (isV21) {
            val instructions = target.implementation!!.instructions
            val superInit = instructions.indices.singleOrNull { index ->
                instructions[index].opcode == Opcode.INVOKE_DIRECT &&
                    ref(instructions[index]) == "Ljava/lang/Object;-><init>()V"
            } ?: throw PatchException("Repository super constructor call not found; unsupported build")
            if (instructions.last().opcode != Opcode.RETURN_VOID ||
                instructions.count { it.opcode == Opcode.RETURN_VOID } != 1 ||
                superInit >= instructions.lastIndex) {
                throw PatchException("Repository constructor shape changed; unsupported build")
            }
            instructions.lastIndex
        } else 0
        target.implementation!!.addInstruction(insertIndex,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE, thisRegister, 1, installRef))
        println("Auto-approve watcher installed in HatchAgentPermissionsRepository." + if (isV21) "<init> (v21)" else "start")
        // Settings row + per-kind toggles need an application context.
        val onCreate = ApplicationOnCreateFingerprint.matchSingle()
        val appTarget = method(onCreate.originalClassDef.type, onCreate.originalMethod.id())
        val appThis = appTarget.implementation!!.registerCount - 1
        val initRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            "Lluvztroy/muse/autoapprove/AutoApproveSettings;", "init",
            listOf("Landroid/content/Context;"), "V")
        appTarget.implementation!!.addInstruction(0,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE, appThis, 1, initRef))
        println("Auto-approve settings initialised in AuraApplication.onCreate.")
    }
}

private fun BytecodePatchContext.applyLongPress() {
    val header = HeaderButtonFingerprint.matchSingle()
    val headerMethod = method(header.originalClassDef.type, header.originalMethod.id())
    val headerImpl = headerMethod.implementation!!
    val iconButtonCall = headerImpl.instructions.indices.singleOrNull { index ->
        ref(headerImpl.instructions[index])?.startsWith(
            "Lcom/facebook/aura/vds/compose/button/AuraElevatedButtonKt;->AuraElevatedIconButton-"
        ) == true
    } ?: throw PatchException("Side Panel icon-button call changed; unsupported build")
    val callRegisters = headerImpl.instructions[iconButtonCall].registersUsed
    // AuraElevatedIconButton(icon, description, onClick, modifier, ..., scope, ...)
    val onClickRegister = callRegisters[2]
    val scopeParamRegister = headerImpl.registerCount - 3
    val scopeRegister = headerImpl.instructions.indices.firstNotNullOfOrNull { index ->
        val instruction = headerImpl.instructions[index]
        if (instruction.opcode == Opcode.MOVE_OBJECT_FROM16 &&
            (instruction as? TwoRegisterInstruction)?.registerB == scopeParamRegister
        ) (instruction as TwoRegisterInstruction).registerA else null
    } ?: throw PatchException("Composer scope register not found")
    val scopeType = header.originalMethod.parameterTypes[4].toString()
    val buttonParamRegister = headerImpl.registerCount -
        header.originalMethod.parameterTypes.size
    val buttonRegister = headerImpl.instructions.indices.firstNotNullOfOrNull { index ->
        val instruction = headerImpl.instructions[index]
        if (instruction.opcode == Opcode.MOVE_OBJECT_FROM16 &&
            (instruction as? TwoRegisterInstruction)?.registerB == buttonParamRegister
        ) (instruction as TwoRegisterInstruction).registerA else null
    } ?: throw PatchException("Side Panel button register not found")
    val maybeWrapRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
        "Lcom/facebook/aura/settings/internal/mcdebug/SidePanelShortcutCallback;", "maybeWrap",
        listOf("Lcom/facebook/aura/header/view/HeaderLeadingButton;",
            "Lkotlin/jvm/functions/Function0;", scopeType),
        "Lkotlin/jvm/functions/Function0;")
    headerImpl.addInstruction(iconButtonCall,
        com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c(
            Opcode.INVOKE_STATIC, 3, buttonRegister, onClickRegister, scopeRegister, 0, 0, maybeWrapRef))
    headerImpl.addInstruction(iconButtonCall + 1, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, onClickRegister))

    val surface = IconSurfaceFingerprint20.matchSingle()
    val surfaceMethod = method(surface.originalClassDef.type, surface.originalMethod.id())
    val surfaceImpl = surfaceMethod.implementation!!
    val surfaceCall = surfaceImpl.instructions.indices.singleOrNull { index ->
        ref(surfaceImpl.instructions[index])?.startsWith(
            "Lcom/facebook/aura/vds/compose/surface/AuraElevatedSurfaceKt;->auraElevatedSurface("
        ) == true
    } ?: throw PatchException("Elevated icon surface call changed; unsupported build")
    val surfaceRegisters = surfaceImpl.instructions[surfaceCall].registersUsed
    // auraElevatedSurface(modifier, colors, shape, interaction, onClick)
    val modifierRegister = surfaceRegisters[0]
    val surfaceOnClickRegister = surfaceRegisters[4]
    val modifierType = surface.originalMethod.parameterTypes[3].toString()
    // Composer scope is parameter 11 (a Float param precedes it).
    val surfaceScopeType = surface.originalMethod.parameterTypes[11].toString()
    val surfaceScopeRegister = surfaceImpl.instructions.indices.firstNotNullOfOrNull { index ->
        val instruction = surfaceImpl.instructions[index]
        if (instruction.opcode == Opcode.INVOKE_INTERFACE &&
            ref(instruction)?.startsWith("$surfaceScopeType->") == true
        ) instruction.registersUsed.firstOrNull() else null
    } ?: throw PatchException("Composer scope register not found")
    surfaceMethod.addInstructions(surfaceCall, """
        invoke-static {v$modifierRegister, v$surfaceOnClickRegister, v$surfaceScopeRegister}, Lcom/facebook/aura/settings/internal/mcdebug/SidePanelShortcutCallback;->maybeAttachLongPress($modifierType${"Lkotlin/jvm/functions/Function0;"}$surfaceScopeType)$modifierType
        move-result-object v$modifierRegister
        invoke-static {v$surfaceOnClickRegister, v$surfaceOnClickRegister}, Lcom/facebook/aura/settings/internal/mcdebug/SidePanelShortcutCallback;->maybeKeepDefaultTap(Lkotlin/jvm/functions/Function0;Lkotlin/jvm/functions/Function0;)Lkotlin/jvm/functions/Function0;
        move-result-object v$surfaceOnClickRegister
    """.trimIndent())
    println("Debug long-press added to the Side Panel menu; tap behavior remains delegated to the original callback.")
}

val museDebugLongPress20 = bytecodePatch(
    name = "Debug settings long-press",
    description = "Open Internal Settings by long-pressing the top-left menu button.",
    default = true
) {
    compatibleWith(longPressCompatibility20)
    dependsOn(museMcDebug)
    extendWith("muse/longpress20.dex")
    execute { applyLongPress() }
}

val museJsonFlags = bytecodePatch(
    name = "Import/export Mobile Config overrides",
    description = "Copy the app's mc_overrides.json file in and out.",
    default = true
) {
    compatibleWith(museCompatibility)
    dependsOn(museMcDebug)
    extendWith("muse/jsonbridge.dex")
    execute {
        // OptionsMenu bodies differ structurally between versions, not only
        // by obfuscated names, so the per-version smali groups stay. The
        // fingerprint check above replaces the old opcode-hash guard.
        replaceBodies(Resolved.behavior.jsonGroup,
            setOf("Lcom/facebook/aura/main/AuraMainActivity;->onActivityResult(IILandroid/content/Intent;)V"))
        if (packageMetadata.versionName == "16.0.0.2.159") wireMuse16JsonActions()
    }
}

// Phone browser engine (21.0.0.28.138 only): the local-browser native
// engine ships as a downloadable Voltron split, and Play SplitInstall
// refuses deferred installs for patched/sideloaded builds, so the phone
// browser never registers (eligibility engine_not_installed). Bundle
// the engine .so (sha256 d5a7e542cf19b093b733835b73163101b8095a62c5
// 08b6163ef33c9ea5f7dabe, verified against
// assets/app_modules/contents/browser_engine.json) into lib/, declare
// browser_engine built_in in app_modules.json, and report the split as
// present. The built-in loader only opens assets/browser_engine/
// libs.txt (existence check, contents not parsed on that path), but
// SoLoader registerApplicationSplit (LX/9Zn;->A03) then registers an
// ExtractFromApkSoSource with regex
// ^assets/browser_engine/([^/]+)/([^/]+\.so)$ for built-in modules:
// the .so must ALSO live under assets/browser_engine/<abi>/ or the
// asset-libs source is empty, the engine never loads, and browser
// tasks register then get lost to cloud (bundle 1.4.6 on device).
// lib/ copy stays for System/JNA loadLibrary via nativeLibraryDir.
// Bundle 1.4.8, dex-verified next failure: removing browser_engine from
// downloadable breaks Voltron metadata load for every module.
// LX/9YV;->A05 parses app_modules.json, then for each known module
// whose hardcoded type LX/9VN;->A01 is DOWNLOADABLE (all of them) it
// requires a downloadable entry, else throws "Module %s is not present
// in downloadable metadata map", logs "Error loading downloadable
// module metadata" and returns false. LX/9YX;->A00 (the LOAD_ONLY task
// LocalBrowserEngineModule.A02 submits) checks that result and
// completes with an error without loading anything, so the task is
// lost to cloud even though eligibility registered the browser. Keep
// the downloadable entry AND add built_in. Packaging would still be
// REMOTE (no split file, no download.zip) and LOAD_ONLY refuses
// REMOTE, and the loader LX/9Xw;->A03 throws VoltronModuleNotFound
// before its built-in libs.txt path, so also bypass the Voltron load
// task in LocalBrowserEngineModule.A02: the bundled lib/ .so is
// extracted (extractNativeLibs=true) and UniFFI JNA preloads it via
// System.loadLibrary("hatch_browser_core_uniffi") from
// nativeLibraryDir, which is all the Voltron load was for.
private val phoneBrowserCompatibility = Compatibility(
    packageName = ORIGINAL, name = "Muse", apkFileType = ApkFileType.APK_REQUIRED,
    targets = listOf(AppTarget(version = "21.0.0.28.138", versionCode = 1062601821, minSdk = 29))
)
private fun requirePhoneBrowserInput(metadata: PackageMetadata) {
    if (metadata.packageName != ORIGINAL ||
        metadata.versionName != "21.0.0.28.138" ||
        metadata.versionCode != "1062601821") {
        throw PatchException("Phone browser engine requires Muse 21.0.0.28.138 (1062601821) exactly.")
    }
}
private val musePhoneBrowserResources = rawResourcePatch {
    execute {
        requirePhoneBrowserInput(packageMetadata)
        val soBytes = asset("browser_engine/libhatch_browser_core_uniffi.so").use { it.readBytes() }
        val so = get("lib/arm64-v8a/libhatch_browser_core_uniffi.so", true)
        so.parentFile.mkdirs()
        so.writeBytes(soBytes)
        val assetSo = get("assets/browser_engine/arm64-v8a/libhatch_browser_core_uniffi.so", true)
        assetSo.parentFile.mkdirs()
        assetSo.writeBytes(soBytes)
        val libs = get("assets/browser_engine/libs.txt", true)
        libs.parentFile.mkdirs()
        asset("browser_engine/libs.txt").use { input ->
            libs.outputStream().use { output -> input.copyTo(output) }
        }
        val modulesFile = get("assets/app_modules.json")
        val original = modulesFile.readText()
        if (original.split("\"browser_engine\"").size != 2) {
            throw PatchException("Expected exactly one browser_engine entry in app_modules.json")
        }
        // Keep the downloadable entry: LX/9YV;->A05 requires one for
        // every DOWNLOADABLE-typed module or metadata load fails for
        // all modules (see comment above). Only add built_in.
        val builtIn = Regex(""""built_in"\s*:\s*\[\s*\]""")
        val updated = builtIn.replace(original,
            "\"built_in\": [{\"name\": \"browser_engine\", \"requires_native\": true}]")
        if (updated == original || updated.split("\"browser_engine\"").size != 3) {
            throw PatchException("Could not declare browser_engine built_in alongside downloadable")
        }
        modulesFile.writeText(updated)
        println("Phone browser engine bundled: .so ${so.length()} bytes, browser_engine built_in.")
    }
}
// The stock manifest sets extractNativeLibs=false and every stock .so
// is stored uncompressed/page-aligned; the patcher writes the bundled
// engine .so deflated, which the installer then refuses to extract
// (INSTALL_FAILED_INVALID_APK, failed to extract native libraries,
// seen on the API 35 CI emulator). Extracting native libs at install
// makes the compressed .so installable everywhere.
private val musePhoneBrowserManifest = resourcePatch {
    execute {
        requirePhoneBrowserInput(packageMetadata)
        document("AndroidManifest.xml").use { doc ->
            val app = doc.getElementsByTagName("application").item(0) as Element
            val current = app.getAttributeNS(ANDROID, "extractNativeLibs")
            if (current != "false") {
                throw PatchException("Expected extractNativeLibs=false, got '$current'")
            }
            app.setAttributeNS(ANDROID, "android:extractNativeLibs", "true")
        }
        println("Phone browser engine: extractNativeLibs=true for bundled .so.")
    }
}
val musePhoneBrowser = bytecodePatch(
    name = "Phone browser engine",
    description = "Bundle the local browser engine so the phone browser registers on patched builds.",
    default = true
) {
    compatibleWith(phoneBrowserCompatibility)
    dependsOn(musePhoneBrowserResources, musePhoneBrowserManifest)
    extendWith("muse/phonebrowser.dex")
    execute {
        requirePhoneBrowserInput(packageMetadata)
        // LX/9Yf;->A01(String)Z = split-present check against
        // ApplicationInfo.splitNames. Report browser_engine present;
        // every other module keeps the original check.
        val target = method("LX/9Yf;", "A01(Ljava/lang/String;)Z")
        target.addInstructions(0, """
            const-string v0, "browser_engine"
            invoke-virtual {p0, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :phone_browser_original
            const/4 v0, 0x1
            return v0
            :phone_browser_original
        """.trimIndent())
        println("Phone browser split-present check patched for browser_engine.")
        // LocalBrowserEngineModule.A02(9Yn, String, Continuation) is the
        // suspend helper that submits the Voltron LOAD_ONLY task for
        // browser_engine and awaits it. That task can never succeed on a
        // patched build (REMOTE packaging, no split file), so complete
        // immediately; UniFFI JNA loads the bundled lib/ .so itself via
        // System.loadLibrary from nativeLibraryDir.
        // Bundle 1.4.16 root cause: A02 does NOT return Unit. Its
        // caller A01 (dex-verified, classes2) does
        // check-cast Throwable on the result and treats null as
        // load success, non-null as the EngineUnavailable to
        // reinstall/throw. Bundles 1.4.8-1.4.15 returned
        // Unit.INSTANCE here, so every engine load threw
        // ClassCastException (Unit cannot be cast to Throwable),
        // which is not IOException, so runtime A04 prepare did
        // not convert it to an EndpointFailure; it propagated
        // uncaught through blocked-policy A02 -> endpoint A0A
        // inventory -> router -> AGJ -> dispatch, no RESULT, no
        // failure constructor, server retried inventory and the
        // task was lost to cloud. Return null = load success.
        val load = method(
            "Lcom/facebook/aura/localbrowser/LocalBrowserEngineModule;",
            "A02(LX/9Yn;Ljava/lang/String;LX/2XS;)Ljava/lang/Object;")
        load.addInstructions(0, """
            const/4 v0, 0x0
            return-object v0
        """.trimIndent())
        println("Phone browser Voltron load bypassed (null = load success); engine loads from bundled lib/.")
        // Bundle 1.4.9: bypassing the Voltron load also skips
        // registerApplicationSplit, so SoLoader has no browser_engine
        // split source when engine create (LX/CJz) resolves the .so
        // path, and tasks register then get lost to cloud (1.4.8 on
        // device). Install an early init helper at application attach
        // that loads the bundled .so from nativeLibraryDir, sets the
        // UniFFI libraryOverride properties, initializes UniffiLib
        // (JNA register + checksums) and marks LX/8jO.A01 so engine
        // create skips SoLoader path resolution. It logs loudly under
        // MusePhoneBrowser; the emulator proof greps for SUCCESS.
        val installRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            "Lluvztroy/muse/phonebrowser/PhoneBrowserEngineInit;", "install",
            listOf("Landroid/content/Context;"), "V")
        val attach = ApplicationFingerprint.matchOrNull()
        if (attach != null) {
            val appTarget = method(attach.originalClassDef.type, attach.originalMethod.id())
            val contextRegister = appTarget.implementation!!.registerCount - 1
            appTarget.implementation!!.addInstruction(0,
                com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE, contextRegister, 1, installRef))
            println("Phone browser engine init installed in AuraApplication.attachBaseContext.")
        } else {
            val onCreate = ApplicationOnCreateFingerprint.matchSingle()
            val appTarget = method(onCreate.originalClassDef.type, onCreate.originalMethod.id())
            val thisRegister = appTarget.implementation!!.registerCount - 1
            appTarget.implementation!!.addInstruction(0,
                com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE, thisRegister, 1, installRef))
            println("Phone browser engine init installed in AuraApplication.onCreate.")
        }
        // Bundle 1.4.21: foreground recovery needs the Application
        // itself for activity lifecycle callbacks; the
        // attachBaseContext context is not an Application
        // (emulator logcat proved it), so install from onCreate.
        val recoveryOnCreate = ApplicationOnCreateFingerprint.matchSingle()
        val recoveryTarget = method(recoveryOnCreate.originalClassDef.type,
            recoveryOnCreate.originalMethod.id())
        val recoveryThis = recoveryTarget.implementation!!.registerCount - 1
        val recoveryRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            "Lluvztroy/muse/phonebrowser/PhoneBrowserDiag;",
            "installForegroundRecovery",
            listOf("Landroid/content/Context;"), "V")
        recoveryTarget.implementation!!.addInstruction(0,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE, recoveryThis, 1, recoveryRef))
        println("Phone browser foreground recovery installed in AuraApplication.onCreate.")
        // Bundle 1.4.10: engine init proven on device, tasks still
        // register then get lost to cloud. Every failure on the
        // dispatch path is swallowed into telemetry, so capture it
        // loudly: stage-entry markers plus hooks on every failure
        // construction and the runtime disable, copying the full
        // trail to the clipboard (PhoneBrowserDiag). No behavior
        // change; hooks only observe. Constructor hooks pass p1..
        // (initialized params), never uninitialized this.
        val diag = "Lluvztroy/muse/phonebrowser/PhoneBrowserDiag;"
        // Inline smali cannot reference extension-dex classes
        // (InlineSmaliCompiler NPE, classDef null, 1.4.10 CI), so
        // build invoke-static/range instructions directly, like the
        // engine-init install hook above.
        fun mark(type: String, name: String, ret: String,
                 params: List<String>, helper: String,
                 helperParams: List<String>, startOffset: Int) {
            val matched = Fingerprint(definingClass = type, name = name,
                returnType = ret, parameters = params).matchSingle()
            val impl = matched.method.implementation!!
            val paramWords = params.sumOf { if (it == "J" || it == "D") 2 else 1 }
            val isStatic = matched.method.accessFlags and 0x8 != 0
            val p0 = impl.registerCount - paramWords - if (isStatic) 0 else 1
            val ref = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
                diag, helper, helperParams, "V")
            val helperWords = helperParams.sumOf {
                if (it == "J" || it == "D") 2 else 1 }
            impl.addInstruction(0,
                com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE, p0 + startOffset,
                    helperWords, ref))
            println("Phone browser diag mark $helper on $type->$name")
        }
        fun markP0(type: String, name: String, ret: String,
                   params: List<String>, helper: String) =
            mark(type, name, ret, params, helper, listOf("Ljava/lang/Object;"), 0)
        val handler = "Lcom/facebook/aura/localbrowser/LocalBrowserEndpointNodeHandler;"
        val endpoint = "Lcom/facebook/aura/localbrowser/LocalBrowserEndpoint;"
        val runtime = "Lcom/facebook/aura/localbrowser/LocalBrowserRuntime;"
        val connection = "Lcom/facebook/aura/localbrowser/LocalBrowserConnection;"
        val obj = "Ljava/lang/Object;"
        val cont = "LX/2XS;"
        val json = "Lkotlinx/serialization/json/JsonObject;"
        val str = "Ljava/lang/String;"
        val map = "Ljava/util/Map;"
        val thr = "Ljava/lang/Throwable;"
        mark(handler, "AGJ", obj, listOf("LX/B9I;", cont),
            "agjEntry", listOf(obj, obj, obj), 0)
        markP0(endpoint, "A02", obj, listOf(endpoint, "LX/B9I;", cont, "Lkotlin/jvm/functions/Function1;", json, "J"), "markEndpointA02")
        markP0(endpoint, "A03", obj, listOf(endpoint, "LX/B9I;", cont, json, "J"), "markEndpointA03")
        markP0(endpoint, "A04", obj, listOf(endpoint, "LX/B9I;", cont, json, "J"), "markEndpointA04")
        mark(endpoint, "A0A", obj, listOf("LX/B9I;", cont, "J"),
            "endpointGate", listOf(obj, obj), 0)
        markP0(endpoint, "A0F", "V", listOf(json), "markEndpointA0F")
        markP0(runtime, "A01", obj, listOf("Landroid/content/Context;", runtime, "Lcom/facebook/aura/localbrowser/LocalBrowserTask;", str, cont, "J"), "markRuntimeSession")
        markP0(runtime, "A03", obj, listOf(runtime, str, cont), "markRuntimeLoad")
        markP0(runtime, "A04", obj, listOf(runtime, cont, "J"), "markRuntimePrepare")
        markP0(runtime, "A05", obj, listOf(runtime, cont, "Lkotlin/jvm/functions/Function1;"), "markRuntimeCreate")
        markP0(connection, "A0F", obj, listOf(cont, "J"), "markConnectionPrepare")
        markP0(connection, "A03", obj, listOf(connection, cont, "J"), "markConnectionA03")
        mark("Lcom/facebook/aura/localbrowser/LocalBrowserEndpointFailure;",
            "<init>", "V",
            listOf(str, "Z", str, str, map, map, map, "I", "LX/07n;"),
            "endpointFailure", listOf(str, "Z", str, str, map, map, map, "I"), 1)
        mark("Lcom/facebook/aura/localbrowser/core/BrowserEngineCreateFailure;",
            "<init>", "V", listOf(str, thr),
            "createFailure", listOf(str, thr), 1)
        mark("Lcom/facebook/aura/localbrowser/LocalBrowserEngineUnavailable;",
            "<init>", "V", listOf(str, str, thr, map, map),
            "engineUnavailable", listOf(str, str, thr, map, map), 1)
        mark(runtime, "A0D", "V", listOf(runtime, str, thr),
            "runtimeDisabled", listOf(obj, str, thr), 0)
        println("Phone browser diag failure hooks installed.")
        // Bundle 1.4.11: on device (1.4.10) a lost task left the
        // clipboard empty, which proves only that no failure
        // constructor fired, not where the task stopped (stage
        // markers were trail-only). Trace the earlier chain and
        // copy the timestamped trail to the clipboard at each
        // stage, so the last snapshot names the furthest stage
        // reached. Dex-verified chain (21.0.0.28.138): gateway
        // connection state (LX/7Q3 emit, X.6b3 connected sets the
        // dispatcher owner job + generation, X.6b4/X.6b1 clears
        // it) -> HatchNodeClient.A08 builds the registration
        // snapshot (LX/7VY local-browser case computes eligibility
        // reason: experiment_disabled/user_disabled/
        // runtime_disabled/profile_unsupported/engine_unavailable/
        // engine_not_installed, emitted via
        // LocalBrowserTelemetry.A05 local_browser_eligibility;
        // ineligible skips all browser_endpoint_* metadata,
        // unchanged snapshot is not re-sent) ->
        // HatchClientCapabilitiesProtocol.A02 sends
        // client.register_capabilities -> server client.invoke
        // frame enters HatchNodeClient.A0I, handler lookup over
        // dispatcher lazy list [LocalBrowserNodeHandler,
        // LocalBrowserEndpointNodeHandler] by AKO() command set
        // (single match or ambiguous_command), owner job must be
        // present or it falls back to NodeCommandService/
        // WorkManager -> dispatch$2 under GatewayWorkLease ->
        // handler AGJ. Runtime.A08 requests reregistration
        // (NodeClient.A0V) when eligibility inputs change.
        val nodeClient = "Lcom/facebook/aura/nodes/HatchNodeClient;"
        val protocol = "Lcom/facebook/aura/nodes/snapshot/HatchClientCapabilitiesProtocol;"
        markP0(nodeClient, "A08", obj, listOf(nodeClient, cont), "markRegistrationBuild")
        markP0(nodeClient, "A09", obj, listOf(nodeClient, cont, "LX/7pW;"), "markRegisterLoop")
        markP0(protocol, "A02", obj,
            listOf("Lcom/facebook/aura/nodes/json/ClientRegisterCapabilitiesParamsJson;", cont),
            "markRegistrationSend")
        markP0(runtime, "A08", "V", emptyList(), "markReregister")
        markP0(runtime, "A0A", "V", listOf(runtime), "markRuntimeA0A")
        mark("Lcom/facebook/aura/localbrowser/LocalBrowserTelemetry;",
            "A05", "V", listOf("LX/6bV;", "Ljava/lang/Long;", str, str, map),
            "telemetry", listOf(obj, "Ljava/lang/Long;", str, str, map), 0)
        mark("LX/7Q3;", "emit", obj, listOf(obj, cont),
            "connectionState", listOf(obj), 1)
        mark(nodeClient, "A0I", "V", listOf(nodeClient, json),
            "invokeFrame", listOf(obj, obj), 0)
        markP0("Lcom/facebook/aura/nodes/HatchNodeInvocationDispatcher\$dispatch\$2;",
            "invokeSuspend", obj, listOf(obj), "dispatchEntry")
        mark(handler, "<init>", "V", listOf("LX/4ue;"),
            "markHandlerCreated", listOf(obj), 1)
        mark("Lcom/facebook/aura/localbrowser/LocalBrowserNodeHandler;",
            "<init>", "V", listOf("LX/4ue;"),
            "markHandlerCreated", listOf(obj), 1)
        println("Phone browser diag earlier-stage hooks installed.")
        // Bundle 1.4.12: on device (1.4.11) registration is
        // eligible, then the server repeatedly invokes
        // browser.endpoint.v1; every invoke reaches AGJ ->
        // endpoint A0A (browser.task.inventory, handler A04
        // router inventory branch) -> runtime A04 prepare
        // (withTimeoutOrNull budget, CLq case 30) and completes
        // in ~0.3s with no failure constructor, no endpoint
        // A02/A03/A04 mutation, no runtime A01 session and no
        // A05 create marker, then inventory is invoked again
        // and the task is lost to cloud. A04 double entry is
        // suspend/resume, not a retry loop in prepare. Capture
        // the exact method + params the server sends, the exact
        // DCV result json we return, all local-browser
        // telemetry, and the registration metadata map.
        mark(handler, "A04", obj,
            listOf(handler, "LX/B9I;", str, map, cont, json, "J"),
            "handlerRouter",
            listOf(obj, obj, str, map, obj, obj, "J"), 0)
        mark("LX/DCV;", "<init>", "V", listOf(json),
            "resultJson", listOf(obj), 1)
        mark(protocol, "A02", obj,
            listOf("Lcom/facebook/aura/nodes/json/ClientRegisterCapabilitiesParamsJson;", cont),
            "registrationParams", listOf(obj), 1)
        markP0(runtime, "A0G", obj,
            listOf("Landroid/content/Context;", cont, "J", "Z"),
            "markRuntimeA0G")
        markP0(runtime, "A0I", obj, listOf(cont, "J"),
            "markRuntimeA0I")
        markP0(runtime, "A0J", obj, listOf(cont, "J"),
            "markRuntimeA0J")
        markP0(endpoint, "A05", obj, listOf(endpoint, cont, "J"),
            "markEndpointA05")
        markP0("Lcom/facebook/aura/localbrowser/LocalBrowserBlockedPolicy;",
            "A02", obj, listOf(cont, "Lkotlin/jvm/functions/Function1;"),
            "markBlockedPolicy")
        println("Phone browser diag method/result hooks installed.")
        // Bundle 1.4.13: 1.4.12 on device still inventory-only;
        // RESULT/REGISTRATION lines never survived the paste and
        // blocked-policy A02 fires every inventory. Dex-verified:
        // BlockedPolicy.A02 is ensure-policy-engine (mutex, return
        // if engine stored, else create via runtime A0I, enable
        // blocked policy on it, store); inventory (endpoint A0A)
        // returns blocked/header policy inventory from the Rust
        // engine, policy_revision, bindings, targets, and SDK
        // capabilities only when the DCa gate (generation + MC
        // flag C11916lh.A05, set at registration) is true. No
        // endpoint A05/A0J marker on device means SDK capabilities
        // were omitted from every inventory, a plausible reason
        // the server keeps inventorying and never sends the
        // register/policy mutations. Force the gate on: DCa
        // constructor boolean (p3, after long p1-p2) := true.
        val dca = Fingerprint(definingClass = "LX/DCa;", name = "<init>",
            returnType = "V", parameters = listOf("J", "Z")).matchSingle()
        dca.method.addInstructions(0, "const/4 p3, 0x1")
        println("Phone browser SDK capabilities gate forced on (DCa).")
        // Bundle 1.4.14: 1.4.13 on device registered
        // client_enabled=true, client_default=false,
        // background_start=false, policyBytes null, server
        // inventory-only, task lost to cloud. Dex-verified
        // LX/7VY case 3: client_default is MC flag
        // C11916lh.A02, background_start is foreground-service
        // state LX/7N9.A01. create_target requires installed
        // policy bytes, which only arrive via the server
        // browser.task.blocked_policy mutation, so policy
        // install is downstream of the server choosing the
        // device. registrationParams (protocol A02 hook above)
        // now forces client_default and background_start true
        // in the metadata map before the send; the real policy
        // is still server-sent, never synthesized.
        println("Phone browser client_default/background_start forced true at registration.")
        // Bundle 1.4.15: 1.4.14 on device still inventory-only,
        // same blocked-policy instance, policyBytes null, no
        // RESULT (DCV constructor never fires, hook verified in
        // patched dex), no endpoint-failure constructor, no
        // runtime A05 create marker, no endpoint A05/A0J SDK
        // capabilities marker. Dex-verified: A0A inventory
        // either returns a JsonObject (handler wraps in DCV) or
        // throws EndpointFailure/Serialization/Api, all caught
        // in AGJ and wrapped in DCV; none happened, so a generic
        // Throwable propagates uncaught through AGJ/dispatch and
        // the server retries inventory. The SDK-capabilities
        // gate (DCa != null && DCa.A01 && DCa.A00 == B9I.A00 in
        // endpoint A0A inventory and A04 mutate) also never
        // passed despite the 1.4.13 boolean force. Force the
        // gate by NOP-ing its three branches in both methods,
        // dump the gate inputs at A0A entry, and capture the
        // exact Throwable from the continuation result field on
        // AGJ/dispatch resume (PhoneBrowserDiag.resumeCheck).
        for ((sig, gateParams) in listOf(
            "A0A(LX/B9I;LX/2XS;J)Ljava/lang/Object;" to
                listOf("LX/B9I;", cont, "J"),
            "A04(Lcom/facebook/aura/localbrowser/LocalBrowserEndpoint;LX/B9I;LX/2XS;Lkotlinx/serialization/json/JsonObject;J)Ljava/lang/Object;" to
                listOf(endpoint, "LX/B9I;", cont, json, "J"))) {
            val gateMethod = Fingerprint(definingClass = endpoint,
                name = sig.substringBefore("("), returnType = obj,
                parameters = gateParams).matchSingle().method
            val impl = gateMethod.implementation!!
            var nopped = 0
            for (i in impl.instructions.indices.take(900)) {
                val insn = impl.instructions[i]
                val ref = try {
                    (insn as? ReferenceInstruction)?.reference?.toString() ?: ""
                } catch (t: Throwable) {
                    println("Phone browser SDK gate ref failed at $i in $sig: $t")
                    ""
                }
                if (ref.startsWith("LX/DCa;->") ||
                    ref == "LX/DCZ;->A00:LX/DCa;") {
                    // Next conditional branch is a gate branch.
                    for (j in i + 1..minOf(i + 4, impl.instructions.size - 1)) {
                        val op = impl.instructions[j].opcode
                        if (op == Opcode.IF_EQZ || op == Opcode.IF_NEZ ||
                            op == Opcode.IF_EQ || op == Opcode.IF_NE) {
                            try {
                                impl.replaceInstruction(j,
                                    com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x(Opcode.NOP))
                            } catch (t: Throwable) {
                                println("Phone browser SDK gate replace failed at $j in $sig: $t")
                                throw t
                            }
                            nopped++
                            break
                        }
                    }
                }
            }
            println("Phone browser SDK gate branches NOP-ed in $sig: $nopped")
            if (nopped != 3) throw PatchException(
                "Expected 3 DCa gate branches in $sig, got $nopped")
        }
    }
}

// Phone browser desktop mode toggle (bundle 1.4.19, 21.0.0.28.138
// only; 1.4.18 was forced on, this makes it a real toggle): stock
// LX/6Xb.A00 creates every LocalBrowserWebView and rewrites the
// default WebView UA to a frozen mobile Chrome UA ("(Linux; Android
// 10; K)", "Mobile" token kept, client-hints MOBILE=true), so sites
// that block mobile browsers (Messenger web) refuse the phone
// browser. LX/2lW <init>(densityDpi) fixes the automation viewport
// at 384x832 CSS px (A00 density/160 scale, A02 packed
// width<<32|height, LX/2MG.A0K). LocalBrowserTarget.A0a(String) is
// the navigation entry (normalize, LX/4N9.A01, loadUrl on field
// A0Y WebView; rendering A0X, its LX/2lW A0D). Dex-verified in the
// stock 21.0.0.28.138 apk. This patch is a separate selectable
// option on top of the phone browser engine patch; it touches
// neither engine load (1.4.16 null return) nor diag (1.4.17
// file-only), so both fixes stay intact.
// Toggle, two sides: user Settings row -> SharedPreferences
// (default on, the 1.4.18 behaviour until changed); agent
// per-target override via marker navigation
// https://muse-desktop-mode.invalid/on|off|auto?next=<url>,
// intercepted at Target.A0a entry, never writing the user pref.
// Effect: UA + client-hints reapplied before every navigation
// load, so a change applies from the next navigation; LX/2lW
// packed viewport set at creation and updated on toggle.
// Hooks: LX/6Xb.A00 single return -> apply(webView) captures the
// stock mobile UA/metadata and applies the effective mode;
// LX/2lW.<init> before return -> adjustViewport(this);
// Target.A0a entry -> p1 = onNavigate(p0, p1);
// AuraApplication.onCreate -> desktop settings row init.
// Bundle 1.4.24: the identity is no longer the stock frozen UA.
// PhoneBrowserIdentity reports the browser the phone really is:
// the Chromium version from the live client hints (or from the
// installed WebView provider package), the real Android release
// and device model, no "Version/4.0" and no "wv" marker, and client
// hints that agree with it. PhoneBrowserChallenge handles a
// Cloudflare challenge: the page settles 12s, the widget is clicked
// with a real MotionEvent at its own position (never a JavaScript
// fake click), the target URL is loaded again when the widget does
// not pass, and cf_clearance is verified and kept. The 1.4.22
// "no UA spoofing, no automation-signal hiding, no synthesized
// click" rule is removed by that bundle.
val musePhoneBrowserDesktop = bytecodePatch(
    name = "Phone browser desktop mode",
    description = "Phone browser identity and Cloudflare challenge flow: the browser reports the Chromium version, Android release and device model it really runs (no frozen user agent, no WebView markers), and a challenge page is settled, clicked with a real pointer event and re-navigated instead of hanging. The desktop toggle (desktop user agent and 1280x800 viewport when on) stays in Settings.",
    default = true
) {
    compatibleWith(phoneBrowserCompatibility)
    dependsOn(musePhoneBrowser)
    extendWith("muse/phonebrowser.dex")
    execute {
        requirePhoneBrowserInput(packageMetadata)
        val helper = "Lluvztroy/muse/phonebrowser/PhoneBrowserDesktopMode;"
        val create = method("LX/6Xb;",
            "A00(Landroid/content/Context;Ljava/lang/String;Ljava/util/Map;Lkotlin/jvm/functions/Function0;)Lcom/facebook/aura/localbrowser/LocalBrowserWebView;")
        val createImpl = create.implementation!!
        val returns = createImpl.instructions.indices.filter {
            createImpl.instructions[it].opcode == Opcode.RETURN_OBJECT
        }
        if (returns.size != 1) throw PatchException(
            "Expected exactly one return-object in LX/6Xb.A00, got ${returns.size}")
        val returnIndex = returns.single()
        val webViewRegister = (createImpl.instructions[returnIndex] as
            com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction).registerA
        val applyRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            helper, "apply", listOf("Landroid/webkit/WebView;"), "V")
        createImpl.addInstruction(returnIndex,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE, webViewRegister, 1, applyRef))
        println("Phone browser desktop mode hook installed in LX/6Xb.A00 (register v$webViewRegister).")
        val viewport = method("LX/2lW;", "<init>(I)V")
        val viewportImpl = viewport.implementation!!
        val wideConstants = viewportImpl.instructions.indices.filter {
            viewportImpl.instructions[it].opcode == Opcode.CONST_WIDE_HIGH16
        }
        if (wideConstants.size != 3) throw PatchException(
            "Expected 3 const-wide/high16 in LX/2lW.<init>, got ${wideConstants.size}")
        val expected = listOf(160.0, 384.0, 832.0)
        for ((slot, index) in wideConstants.withIndex()) {
            val insn = viewportImpl.instructions[index] as
                com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction21lh
            if (insn.wideLiteral != java.lang.Double.doubleToRawLongBits(expected[slot])) {
                throw PatchException(
                    "LX/2lW viewport constant $slot changed: ${insn.wideLiteral}")
            }
        }
        if (viewportImpl.instructions.last().opcode != Opcode.RETURN_VOID ||
            viewportImpl.instructions.count { it.opcode == Opcode.RETURN_VOID } != 1) {
            throw PatchException("LX/2lW.<init> shape changed; unsupported build")
        }
        val viewportThis = viewportImpl.registerCount - 2
        val adjustRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            helper, "adjustViewport", listOf("Ljava/lang/Object;"), "V")
        viewportImpl.addInstruction(viewportImpl.instructions.lastIndex,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE, viewportThis, 1, adjustRef))
        println("Phone browser desktop viewport hook installed in LX/2lW.<init> (toggle-sized, not forced).")
        val navigate = method(
            "Lcom/facebook/aura/localbrowser/LocalBrowserTarget;",
            "A0a(Ljava/lang/String;)Z")
        val navigateImpl = navigate.implementation!!
        val navThis = navigateImpl.registerCount - 2
        val navUrl = navigateImpl.registerCount - 1
        val navigateRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            helper, "onNavigate",
            listOf("Ljava/lang/Object;", "Ljava/lang/String;"),
            "Ljava/lang/String;")
        navigateImpl.addInstruction(0,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c(
                Opcode.INVOKE_STATIC, 2, navThis, navUrl, 0, 0, 0,
                navigateRef))
        navigateImpl.addInstruction(1,
            BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, navUrl))
        println("Phone browser desktop navigation hook installed in LocalBrowserTarget.A0a.")

        // Bundle 1.4.20: agent navigation is CDP Page.navigate from
        // the Rust engine and never calls Target.A0a
        // (navigateFromUser), so the 1.4.19 marker loaded for real
        // and DNS-failed on device. Intercept on the WebViewClient
        // LX/4Yq instead: shouldInterceptRequest (pre-network),
        // shouldOverrideUrlLoading (link/JS), onPageStarted (CDP).
        // Entry hook: helper result in v0, early-return when handled.
        fun clientHook(sig: String, helperName: String,
                       helperParams: String, helperReturn: String,
                       earlyReturn: String) {
            val m = method("LX/4Yq;", sig)
            val moveResult = if (helperReturn == "Z") "move-result"
                else "move-result-object"
            m.addInstructions(0, """
                invoke-static {p1, p2}, $helper->$helperName($helperParams)$helperReturn
                $moveResult v0
                if-eqz v0, :desktop_original
                $earlyReturn
                :desktop_original
            """.trimIndent())
            println("Phone browser desktop client hook installed in LX/4Yq.$sig.")
        }
        clientHook(
            "shouldInterceptRequest(Landroid/webkit/WebView;Landroid/webkit/WebResourceRequest;)Landroid/webkit/WebResourceResponse;",
            "onIntercept",
            "Landroid/webkit/WebView;Ljava/lang/Object;",
            "Landroid/webkit/WebResourceResponse;",
            "return-object v0")
        clientHook(
            "shouldOverrideUrlLoading(Landroid/webkit/WebView;Landroid/webkit/WebResourceRequest;)Z",
            "onOverride",
            "Landroid/webkit/WebView;Ljava/lang/Object;",
            "Z", "return v0")
        clientHook(
            "onPageStarted(Landroid/webkit/WebView;Ljava/lang/String;Landroid/graphics/Bitmap;)V",
            "onPageStarted",
            "Landroid/webkit/WebView;Ljava/lang/String;",
            "Z", "return-void")
        // Bundle 1.4.22: ordinary session persistence on page
        // finish (cookie flush + settle wait, PhoneBrowserSession).
        // Helper always returns false, stock handling proceeds.
        // Bundle 1.4.24: the same page-finish hook starts the
        // Cloudflare challenge flow (PhoneBrowserChallenge): settle
        // 12s, click the widget with a real MotionEvent at its own
        // position, load the target URL again, verify cf_clearance.
        clientHook(
            "onPageFinished(Landroid/webkit/WebView;Ljava/lang/String;)V",
            "onPageFinished",
            "Landroid/webkit/WebView;Ljava/lang/String;",
            "Z", "return-void")
        val onCreate = ApplicationOnCreateFingerprint.matchSingle()
        val appTarget = method(onCreate.originalClassDef.type, onCreate.originalMethod.id())
        val appThis = appTarget.implementation!!.registerCount - 1
        val initRef = com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference(
            "Lluvztroy/muse/phonebrowser/PhoneBrowserDesktopSettings;",
            "init", listOf("Landroid/content/Context;"), "V")
        appTarget.implementation!!.addInstruction(0,
            com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc(
                Opcode.INVOKE_STATIC_RANGE, appThis, 1, initRef))
        println("Phone browser desktop settings initialised in AuraApplication.onCreate.")
    }
}

private fun buildMuseLocalTrust() = bytecodePatch(
    name = "Local trust",
    description = "Relax local caller checks. Reduces caller protection.",
    default = true
) {
    compatibleWith(museCompatibility)
    dependsOn(validateMuse)
    execute {
        val behavior = Resolved.behavior
        transplantBody(Resolved.serviceTrust!!, "serviceTrust")
        if (!behavior.serviceOnlyTrust) {
            val trustCheck = Resolved.trustCheck!!
            classMethod(trustCheck) {
                it.parameterTypes.map { p -> p.toString() } == listOf("Landroid/content/Context;") &&
                    it.returnType == "Z"
            }.returnEarly(false)
            trustCheck.method.returnEarly(true)
            val trustStringCheck = classMethod(trustCheck) {
                it.parameterTypes.map { p -> p.toString() } ==
                    listOf("Landroid/content/Context;", "Ljava/lang/String;") && it.returnType == "Z"
            }
            trustStringCheck.returnEarly(true)

            val provider = Resolved.providerTrust!!
            transplantBody(provider, "providerTrust")
            classMethod(provider) {
                it.parameterTypes.size == 2 && it.parameterTypes[1].toString() == "Z" &&
                    it.returnType == "Z"
            }.returnEarly(true)
            if (behavior.providerSelfExtra) {
                classMethod(provider) {
                    it.parameterTypes.map { p -> p.toString() } == listOf(
                        "Landroid/content/Context;", provider.originalClassDef.type, "I"
                    ) && it.returnType == "Z"
                }.returnEarly(true)
            }
            if (behavior.providerContextExtra) {
                classMethod(provider) {
                    it.parameterTypes.map { p -> p.toString() } ==
                        listOf("Landroid/content/Context;") && it.returnType == "Z"
                }.returnEarly(true)
            }

            listOf(Resolved.broadcastA!!, Resolved.broadcastB!!).forEach { broadcast ->
                broadcast.method.returnEarly(true)
                classMethod(broadcast) {
                    it.parameterTypes.map { p -> p.toString() } == listOf(
                        "Landroid/content/BroadcastReceiver;",
                        "Landroid/content/Context;",
                        "Landroid/content/Intent;"
                    ) && it.returnType == "Landroid/content/Intent;"
                }.addInstructions(0, "return-object p3")
            }

            val atomic = Resolved.atomicTrust!!
            atomic.method.returnEarly(true)
            if (behavior.atomicSetters) {
                val atomicClass = mutableClassDefBy(atomic.originalClassDef.type)
                val field = atomicClass.fields.single {
                    it.type == "Ljava/util/concurrent/atomic/AtomicBoolean;"
                }
                atomicClass.methods.filter {
                    it.parameterTypes.isEmpty() && it.returnType == "V" &&
                        it.accessFlags and 0x2 != 0
                }.forEach { setter ->
                    setter.addInstructions(0, """
                        iget-object v0, p0, ${atomic.originalClassDef.type}->${field.name}:Ljava/util/concurrent/atomic/AtomicBoolean;
                        const/4 v1, 0x1
                        invoke-virtual {v0, v1}, Ljava/util/concurrent/atomic/AtomicBoolean;->set(Z)V
                        return-void
                    """.trimIndent())
                }
            }

            val ownApp = Resolved.ownAppCaller!!
            // Caller-identity validation: relax every check except the null
            // identity one. Stock throws SecurityException on a null identity
            // and callers rely on it: AuraDeeplinkHandlerActivity catches that
            // SecurityException around the identity lookup, so returning early
            // unconditionally let a null identity through and the handler then
            // dereferenced identity.A03 (package names) -> NPE when a Muse
            // link was opened into the clone. Keep the null throw, skip the rest.
            // (backported from upstream luvztroy/muse-patches 0bab384, bundle 1.3.9)
            ownApp.method.addInstructions(0, """
                if-nez p1, :identity_ok
                new-instance v0, Ljava/lang/SecurityException;
                const-string v1, "Invalid Caller Identity (null)"
                invoke-direct {v0, v1}, Ljava/lang/SecurityException;-><init>(Ljava/lang/String;)V
                throw v0
                :identity_ok
                return-void
            """.trimIndent())
            if (behavior.ownAppExtra) {
                classMethod(ownApp) {
                    it.parameterTypes.map { p -> p.toString() } == listOf(
                        "Landroid/content/Context;",
                        "Landroid/content/Intent;",
                        ownApp.originalClassDef.type
                    ) && it.returnType == "V"
                }.returnEarly()
            }

            applyGateSurgery(behavior)
            applyOwnPackageSurgery(trustCheck, trustStringCheck)
            applyWhatsAppSurgery(behavior)
        }
        println("Local trust applied; server checks unchanged.")
    }
}

private fun BytecodePatchContext.applyGateSurgery(behavior: Behavior) {
    val gate = Resolved.gate!!.method
    val impl = gate.implementation!!
    if (behavior.gateVariant == "field") {
        val fieldRead = impl.instructions.indices.singleOrNull { index ->
            val instruction = impl.instructions[index]
            (instruction.opcode == Opcode.IGET_OBJECT || instruction.opcode == Opcode.SGET_OBJECT) &&
                ref(instruction)?.endsWith(":Ljava/lang/String;") == true &&
                impl.instructions.getOrNull(index + 1)?.opcode == Opcode.IF_EQZ
        } ?: throw PatchException("Gate precheck field read changed; unsupported build")
        val branch = impl.instructions[fieldRead + 1] as? BuilderInstruction21t
            ?: throw PatchException("Gate precheck branch changed")
        impl.replaceInstruction(fieldRead + 1, BuilderInstruction30t(Opcode.GOTO_32, branch.target))
    } else {
        val containsKey = impl.instructions.indices.single {
            ref(impl.instructions[it]) == "Landroid/os/BaseBundle;->containsKey(Ljava/lang/String;)Z"
        }
        val gateIndex = containsKey + 3
        val branch = impl.instructions[gateIndex] as? BuilderInstruction22t
            ?: throw PatchException("Gate permission preflight branch changed")
        if (branch.opcode != Opcode.IF_NE) throw PatchException("Gate permission branch is not IF_NE")
        val target = if (behavior.gateVariant == "containsFallthrough")
            impl.newLabelForIndex(gateIndex + 1) else branch.target
        impl.replaceInstruction(gateIndex, BuilderInstruction30t(Opcode.GOTO_32, target))
    }
}

private fun BytecodePatchContext.applyOwnPackageSurgery(trustCheck: Match, trustStringCheck: MutableMethod) {
    val trustRef = "${trustCheck.originalClassDef.type}->${trustStringCheck.name}" +
        "(Landroid/content/Context;Ljava/lang/String;)Z"
    data class Candidate(val type: String, val method: MutableMethod, val callIndex: Int)
    val candidates = mutableListOf<Candidate>()
    classDefForEach { cls ->
        if (cls.type == trustCheck.originalClassDef.type) return@classDefForEach
        cls.methods.forEach { m ->
            val impl = m.implementation ?: return@forEach
            val instructions = impl.instructions.toList()
            val calls = instructions.indices.filter { ref(instructions[it]) == trustRef }
            if (calls.size == 1) {
                candidates += Candidate(cls.type, method(cls.type, m.id()), calls.single())
            }
        }
    }
    val candidate = candidates.singleOrNull { it.method.implementation!!.instructions.count() > 200 }
        ?: candidates.singleOrNull { it.method.returnType == "Landroid/content/Intent;" }
        ?: throw PatchException(
            "Own-package trust call site not unique: " +
                candidates.joinToString { "${it.type}->${it.method.id()}" }
        )
    val impl = candidate.method.implementation!!
    val registers = impl.instructions[candidate.callIndex].registersUsed
    val contextRegister = registers[0]
    val packageRegister = registers[1]
    candidate.method.addInstructions(candidate.callIndex + 1, """
        invoke-virtual {v$contextRegister}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
        move-result-object v$contextRegister
        invoke-virtual {v$contextRegister, v$packageRegister}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    """.trimIndent())
    impl.removeInstruction(candidate.callIndex)
}

private fun BytecodePatchContext.applyWhatsAppSurgery(behavior: Behavior) {
    val wa = Resolved.whatsApp!!.method
    val impl = wa.implementation!!
    val owner = impl.instructions.indices.single {
        ref(impl.instructions[it]) == "Landroid/content/pm/PackageItemInfo;->packageName:Ljava/lang/String;"
    }
    val query = impl.instructions.indices.single {
        ref(impl.instructions[it]) == "Landroid/content/Context;->getContentResolver()Landroid/content/ContentResolver;"
    }
    if (query <= owner) throw PatchException("WhatsApp query moved before provider check")
    if (behavior.whatsappVariant == "legacy") {
        val equalsCall = impl.instructions.indices.firstOrNull {
            it > owner && ref(impl.instructions[it]) == "Ljava/lang/String;->equals(Ljava/lang/Object;)Z"
        } ?: throw PatchException("WhatsApp provider package comparison changed")
        val branchIndex = equalsCall + 2
        val branch = impl.instructions[branchIndex] as? BuilderInstruction21t
            ?: throw PatchException("WhatsApp provider check branch changed")
        if (branch.opcode != Opcode.IF_EQZ) throw PatchException("WhatsApp provider check is not IF_EQZ")
        impl.replaceInstruction(branchIndex, BuilderInstruction30t(Opcode.GOTO_32, impl.newLabelForIndex(query)))
    } else {
        impl.replaceInstruction(owner, BuilderInstruction30t(Opcode.GOTO_32, impl.newLabelForIndex(query)))
    }
}
