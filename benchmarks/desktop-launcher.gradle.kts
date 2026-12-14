// Applied to the Nucleus desktop host, here and in every backfilled release, so the benchmarks
// launch each ref the same way. Earlier releases did not package the Nucleus host, and `run`
// is a JavaExec task in all of them.

val windows = System.getProperty("os.name").startsWith("Windows")

/**
 * Writes `build/benchmark/launch` (`launch.cmd` on Windows): it starts the app with the JVM,
 * arguments, classpath, main class, and working directory of the `run` task, and passes its own
 * arguments on to the app.
 */
tasks.register("benchmarkLauncher") {
  group = "benchmark"
  description = "Writes a script that launches the app as the run task does."
  // Nucleus registers `run` after this script, so look it up when this task is configured.
  // Read its values rather than mapping its provider, which would make this task run the app.
  val run = tasks.getByName("run") as JavaExec
  val java = run.javaLauncher.map { it.executablePath.asFile.absolutePath }
  val jvmArgs = run.allJvmArgs
  val classpath = run.classpath
  val mainClass = run.mainClass
  val workingDir = run.workingDir.absolutePath
  val folder = layout.buildDirectory.dir("benchmark")
  // Whatever `run` builds first, such as the classpath and the app resources folder.
  dependsOn(run.taskDependencies)
  inputs.files(classpath)
  inputs.property("java", java)
  inputs.property("jvmArgs", jvmArgs)
  inputs.property("mainClass", mainClass)
  inputs.property("workingDir", workingDir)
  outputs.dir(folder)
  doLast {
    val directory = folder.get().asFile
    directory.mkdirs()
    // An argument file keeps a long classpath under Windows' command-line limit.
    val arguments = directory.resolve("launch.args")
    val quoted =
      (jvmArgs + listOf("-cp", classpath.asPath, mainClass.get())).map {
        "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
      }
    arguments.writeText(quoted.joinToString("\n", postfix = "\n"))
    if (windows) {
      directory
        .resolve("launch.cmd")
        .writeText(
          "@cd /d \"$workingDir\"\r\n" + "@\"${java.get()}\" \"@${arguments.absolutePath}\" %*\r\n",
        )
    } else {
      fun shell(value: String) = "'" + value.replace("'", "'\\''") + "'"
      directory.resolve("launch").apply {
        writeText(
          "#!/bin/sh\n" +
            "cd ${shell(workingDir)} || exit 1\n" +
            "exec ${shell(java.get())} ${shell("@" + arguments.absolutePath)} \"$@\"\n",
        )
        setExecutable(true)
      }
    }
  }
}
