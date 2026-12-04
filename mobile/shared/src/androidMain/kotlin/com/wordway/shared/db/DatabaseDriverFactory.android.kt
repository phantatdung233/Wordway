package com.wordway.shared.db

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

fun createAndroidSqlDriver(
    context: Context,
    databaseName: String = "wordway.db",
): SqlDriver = AndroidSqliteDriver(
    schema = WordwayDatabase.Schema,
    context = context,
    name = databaseName,
)
