plugins { kotlin("jvm"); application }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":core"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
application { mainClass.set("com.hgtv.star.web.WebServerKt") }

// 版本檢查用：把建置時的 git commit 寫進資源（web-build.properties），執行中的服務才知道自己是哪一版，
// /api/version 拿它跟原始碼目錄目前的 HEAD 比，落後時網頁會提示「執行 tools/web.sh --restart」。
val buildInfo = tasks.register("webBuildInfo") {
    val out = layout.buildDirectory.dir("generated/buildinfo")
    val repo = rootProject.projectDir.parentFile
    outputs.dir(out)
    outputs.upToDateWhen { false }
    doLast {
        val commit = runCatching {
            val process = ProcessBuilder("git", "-C", repo.path, "rev-parse", "HEAD").redirectErrorStream(true).start()
            process.inputStream.bufferedReader().readText().trim().also { process.waitFor() }
        }.getOrDefault("").takeIf { it.matches(Regex("[0-9a-f]{40}")) }.orEmpty()
        val file = out.get().file("web-build.properties").asFile
        file.parentFile.mkdirs()
        file.writeText("commit=$commit\nbuiltAt=${System.currentTimeMillis()}\n")
    }
}
sourceSets["main"].resources.srcDir(buildInfo)
