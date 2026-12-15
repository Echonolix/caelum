package example

fun checkModules() {
    val modules = System.getProperty("modules").split(',')
    for (module in listOf("xess", "fsr", "dlss")) {
        val name = module.replaceFirstChar { it.uppercase() } + "Runtime"
        val type = try {
            Class.forName("net.echonolix.caelum.$module.$name", false, Thread.currentThread().contextClassLoader)
        } catch (_: ClassNotFoundException) {
            null
        }
        check((type != null) == (module in modules)) { "Unexpected classpath for $module" }
        if (type == null) continue
        val origin = type.protectionDomain.codeSource.location.path
        check(origin.endsWith(".jar") && origin.contains("caelum-$module")) { origin }
        println("Using $module from $origin")
    }
}
