import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing lives outside the repo: ~/.ark-signing/signing.properties (or the file named by
// ARK_SIGNING) points at the keystore and password (new.store / new.alias / new.pass). Without it, release
// builds come out unsigned and debug builds use the normal Android debug key.
//
// Releases are signed with the new key ONLY, with no rotation lineage. 1.6.0 shipped a v3 rotation
// (old key -> new key), but then Android reports the original, leaked key as the app's identity
// (signingCertificateHistory[0], which androidx CallingAppInfo checks against privileged-browser allow
// lists) while Bitwarden & co. record the current key when you trust a browser. The two never match, so
// every passkey request failed with "browser signature does not match". Phones on 1.6.0 accept a
// new-key-only update and drop the old key from their history; phones still on 1.5.x or older must
// install 1.6.0 first (or reinstall).
val signing = Properties().apply {
    val f = file(System.getenv("ARK_SIGNING") ?: "${System.getProperty("user.home")}/.ark-signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasSigning = signing.getProperty("new.store") != null

android {
    namespace = "dev.vis.ark"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "jm.ark.search"
        minSdk = 26
        targetSdk = 36
        versionCode = 78
        versionName = "1.4.10"
        buildConfigField("String", "UPDATE_REPO", "\"jmm1112/Ark-Search\"")
        // Optional release signing certificate SHA-256 pin; Updater always verifies updates match
        // the currently installed app's signing certificate so self-signed / fork releases work safely.
        buildConfigField("String", "UPDATE_CERT_SHA256", "\"\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // -ParkIdSuffix=.base installs a second copy next to the normal one (side-by-side benchmarking).
        providers.gradleProperty("arkIdSuffix").orNull?.let { applicationIdSuffix = it }
        ndk { abiFilters += "arm64-v8a" }
    }

    val debugSigning = if (file("$rootDir/debug.keystore").exists()) {
        signingConfigs.create("debugConfig") {
            storeFile = file("$rootDir/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    } else {
        signingConfigs.getByName("debug")
    }

    signingConfigs {
        if (hasSigning) create("ark") {
            storeFile = file(signing.getProperty("new.store"))
            storePassword = signing.getProperty("new.pass")
            keyAlias = signing.getProperty("new.alias")
            keyPassword = signing.getProperty("new.pass")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasSigning) signingConfigs.getByName("ark") else debugSigning
        }
        debug {
            signingConfig = debugSigning
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "/META-INF/*.kotlin_module") }
    }
}

/**
 * GeckoView before 163 never tells a page that Google Play services refused a passkey sign-in, so the page waits for
 * minutes (Mozilla bug 2093295). Sends the two places that wait for Play services through browser/Passkeys.kt.
 * The build stops here when a GeckoView update brings Mozilla's own fix or changes this code: then remove or redo it.
 */
abstract class PasskeyPatch : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className == "org.mozilla.geckoview.WebAuthnTokenManager"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private val patched = mutableListOf<String>()

            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                val hook = when (name) { "getAssertion" -> "onSignIntent"; "makeCredential" -> "onRegisterIntent"; else -> return next }
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    /** The local the listener was just made from: the GeckoResult the page waits for. */
                    private var result = -1

                    override fun visitVarInsn(opcode: Int, varIndex: Int) {
                        if (opcode == Opcodes.ALOAD) result = varIndex
                        super.visitVarInsn(opcode, varIndex)
                    }

                    override fun visitMethodInsn(opcode: Int, owner: String, method: String, desc: String, itf: Boolean) {
                        if (owner == "com/google/android/gms/tasks/Task" && method == "addOnFailureListener" && name == "getAssertion")
                            error("GeckoView now handles refused passkeys itself: remove PasskeyPatch")
                        if (owner != "com/google/android/gms/tasks/Task" || method != "addOnSuccessListener") {
                            super.visitMethodInsn(opcode, owner, method, desc, itf)
                            return
                        }
                        super.visitVarInsn(Opcodes.ALOAD, result)
                        super.visitMethodInsn(
                            Opcodes.INVOKESTATIC, "dev/vis/ark/browser/Passkeys", hook,
                            "(Lcom/google/android/gms/tasks/Task;Lcom/google/android/gms/tasks/OnSuccessListener;Lorg/mozilla/geckoview/GeckoResult;)Lcom/google/android/gms/tasks/Task;",
                            false,
                        )
                        patched += name
                    }

                    override fun visitMaxs(maxStack: Int, maxLocals: Int) = super.visitMaxs(maxStack + 1, maxLocals)
                }
            }

            override fun visitEnd() {
                check(patched.sorted() == listOf("getAssertion", "makeCredential")) { "GeckoView's passkey code changed, PasskeyPatch fits only $patched" }
                super.visitEnd()
            }
        }
}

androidComponents {
    onVariants { it.instrumentation.transformClassesWith(PasskeyPatch::class.java, InstrumentationScope.ALL) {} }
}

dependencies {
    val gecko = "162.0.20261204170453"
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:$gecko")

    // For browser/Passkeys.kt. The app already gets this through GeckoView.
    compileOnly("com.google.android.gms:play-services-tasks:18.4.0") { isTransitive = false }
    testImplementation("com.google.android.gms:play-services-tasks:18.4.0") { isTransitive = false }
    androidTestCompileOnly("com.google.android.gms:play-services-tasks:18.4.0") { isTransitive = false }

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3:1.5.0-rc01")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    val camerax = "1.4.2"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // Colour schemes from one colour (Settings › Appearance › Colour).
    implementation("com.materialkolor:material-color-utilities:5.0.1")

    // Universal media extractor, FFmpeg muxer/transcoder, aria2c segmented engine & Media3 fallback
    val ytdlp = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdlp")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdlp")
    implementation("io.github.junkfood02.youtubedl-android:aria2c:$ytdlp")
    val media3 = "1.6.1"
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-common:$media3")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.exifinterface:exifinterface:1.4.1")

    // NewPipeExtractor (YouTube JS deciphering, SoundCloud, Bandcamp, PeerTube, MediaCCC)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")

    // On-device tests: ./gradlew connectedX64DebugAndroidTest (emulator) or connectedArm64DebugAndroidTest (phone)
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:core:1.5.0")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}
