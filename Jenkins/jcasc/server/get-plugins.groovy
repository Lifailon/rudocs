Jenkins.instance.pluginManager.plugins
    .sort(false) { it.shortName }
    .each { println "${it.shortName}:${it.version}" }