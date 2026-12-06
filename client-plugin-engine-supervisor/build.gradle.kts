// Pure-Java supervisor (no Kotlin sources, no third-party runtime deps). It is loaded ONCE on the JVM system classpath
// and loads the engine into a disposable URLClassLoader, so a rebuilt engine shadow jar can be hot-reloaded without
// recreating the JVM. The engine's native-backed libraries load once into a shared loader beneath it (SharedRuntime),
// and everything else in the engine jar loads fresh in each reload's child loader.
base {
    archivesName = "projectx-supervisor"
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
