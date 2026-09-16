package xyz.nulldev.ts.config

import ca.gosyer.appdirs.AppDirs
import kotlin.test.Test
import kotlin.test.assertEquals

class ApplicationRootDirTest {
    private val appData = AppDirs { appName = "Tachidesk" }.getUserDataDir()

    @Test fun `DATA_DIR is the data root`() {
        assertEquals("/home/mihon/.local/share/mihon_gateway", rootDir("/home/mihon/.local/share/mihon_gateway"))
    }

    @Test fun `an unset DATA_DIR keeps the Tachidesk app data dir`() {
        assertEquals(appData, rootDir(null))
    }

    @Test fun `an empty DATA_DIR keeps the Tachidesk app data dir`() {
        assertEquals(appData, rootDir(""))
    }

    @Test fun `the root dir of this process is the DATA_DIR its environment sets`() {
        assertEquals("/srv/mihon-data", ApplicationRootDir)
    }
}
