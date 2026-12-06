package org.projectx.core.sqlite

import java.sql.Driver
import java.sql.DriverManager

/**
 * The injected engine loads through a child URLClassLoader that DriverManager's ServiceLoader
 * auto-registration never scans, so a plain getConnection fails with "No suitable driver found".
 * Registering explicitly through this class's loader is a no-op on a normal classpath.
 */
object SqliteDriver {

    private const val SQLITE_DRIVER = "org.sqlite.JDBC"

    private var registered = false

    @Synchronized
    fun register() {
        if (registered) return
        runCatching {
            // Shared between engine reloads, so a previous engine may have registered it already.
            if (DriverManager.drivers().noneMatch { it.javaClass.name == SQLITE_DRIVER }) {
                DriverManager.registerDriver(Class.forName(SQLITE_DRIVER).getDeclaredConstructor().newInstance() as Driver)
            }
        }
        registered = true
    }
}
