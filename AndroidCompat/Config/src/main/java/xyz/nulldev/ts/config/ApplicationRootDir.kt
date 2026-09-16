package xyz.nulldev.ts.config

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import ca.gosyer.appdirs.AppDirs

const val CONFIG_PREFIX = "suwayomi.tachidesk.config"

val ApplicationRootDir: String
    get() = rootDir(System.getenv("DATA_DIR"))

fun rootDir(dataDir: String?): String =
    if (!dataDir.isNullOrBlank()) {
        dataDir
    } else {
        System.getProperty(
            "$CONFIG_PREFIX.server.rootDir",
            AppDirs { appName = "Tachidesk" }.getUserDataDir(),
        )
    }
