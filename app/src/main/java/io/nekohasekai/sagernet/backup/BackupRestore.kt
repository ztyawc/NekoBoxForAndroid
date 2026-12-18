package io.nekohasekai.sagernet.backup

import android.os.Parcel
import androidx.sqlite.db.SupportSQLiteDatabase
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.fmt.KryoConverters
import moe.matsuri.nb4a.utils.Util
import org.json.JSONObject
import org.json.JSONTokener
import java.io.InputStream

internal class BackupRestore private constructor(
    val profiles: List<ProxyEntity>?,
    val groups: List<ProxyGroup>?,
    val rules: List<RuleEntity>?,
    val settings: List<KeyValuePair>?,
    private val favorites: List<Long>
) {
    class TooLarge : IllegalArgumentException()

    companion object {
        private const val MAX_CHARS = 16 * 1024 * 1024
        private const val MAX_ENTRIES = 50000

        fun read(stream: InputStream): JSONObject {
            val text = StringBuilder()
            stream.bufferedReader().use { reader ->
                val chunk = CharArray(8192)
                while (true) {
                    val n = reader.read(chunk)
                    if (n < 0) break
                    if (text.length + n > MAX_CHARS) throw TooLarge()
                    text.append(chunk, 0, n)
                }
            }
            val tokens = JSONTokener(text.toString())
            val json = tokens.nextValue() as JSONObject
            require(tokens.nextClean() == '\u0000')
            require(json.opt("version") == 1)
            require(json.has("profiles") || json.has("rules") || json.has("settings"))
            return json
        }

        fun encode(json: JSONObject): String {
            for (key in listOf("profiles", "groups", "rules", "settings")) {
                if ((json.optJSONArray(key)?.length() ?: 0) > MAX_ENTRIES) throw TooLarge()
            }
            return json.toString().also { if (it.length > MAX_CHARS) throw TooLarge() }
        }

        private fun <T> JSONObject.decode(key: String, create: (Parcel) -> T): List<T> {
            val entries = getJSONArray(key)
            if (entries.length() > MAX_ENTRIES) throw TooLarge()
            return List(entries.length()) { index ->
                val entry = entries[index] as String
                require(entry.isNotEmpty() && entry.all { it in '0'..'9' || it in 'a'..'z' ||
                    it in 'A'..'Z' || it in "-_+/=" })
                val data = Util.b64Decode(entry)
                require(data.isNotEmpty() && data.size % 4 == 0)
                val parcel = Parcel.obtain()
                try {
                    parcel.unmarshall(data, 0, data.size)
                    parcel.setDataPosition(0)
                    create(parcel).also { require(parcel.dataAvail() == 0) }
                } finally {
                    parcel.recycle()
                }
            }
        }

        fun prepare(json: JSONObject, profiles: Boolean, rules: Boolean, settings: Boolean): BackupRestore {
            require(profiles || rules || settings)
            val nodes = if (profiles) json.decode("profiles") {
                KryoConverters.readBackup(ProxyEntity(), it.createByteArray()!!).also { node ->
                    node.requireBean()
                }
            } else null
            val groups = if (profiles) json.decode("groups") {
                KryoConverters.readBackup(ProxyGroup(), it.createByteArray()!!)
            } else null
            if (groups != null) {
                val extra = if (json.has("groupOptions")) json.getJSONObject("groupOptions") else null
                for (group in groups) {
                    extra?.getJSONObject(group.id.toString())?.let {
                        group.isSelector = it.getBoolean("selector")
                        group.frontProxy = it.getLong("front")
                        group.landingProxy = it.getLong("landing")
                    }
                }
            }
            val routes = if (rules) json.decode("rules") { parcel ->
                // Guard the variable-length set in the original v1 Parcel before allocation.
                parcel.readLong()
                repeat(2) { requireNotNull(parcel.readString()) }
                parcel.readLong()
                require(parcel.readInt() in 0..1)
                repeat(7) { requireNotNull(parcel.readString()) }
                parcel.readLong()
                require(parcel.dataAvail() >= 4)
                val count = parcel.readInt()
                require(count in 0..(parcel.dataAvail() / 4))
                repeat(count) { requireNotNull(parcel.readString()) }
                require(parcel.dataAvail() == 0)
                parcel.setDataPosition(0)
                ParcelizeBridge.createRule(parcel)
            } else null
            val preferences = if (settings) json.decode("settings") {
                KeyValuePair.CREATOR.createFromParcel(it)
            } else null
            val favorites = if (nodes != null && json.has("favorites")) {
                val list = json.getJSONArray("favorites")
                require(list.length() <= nodes.size)
                List(list.length()) { i ->
                    when (val value = list.get(i)) {
                        is Int -> value.toLong()
                        is Long -> value
                        else -> error("Invalid favorite")
                    }
                }
            } else emptyList()
            return BackupRestore(nodes, groups, routes, preferences, favorites).apply {
                preferences?.let { rows ->
                    require(rows.map { it.key }.toSet().size == rows.size)
                    rows.forEach {
                        require(it.key.isNotBlank())
                        require(it.key != ProfileMarks.RECENT && it.key != ProfileMarks.FAVORITES)
                        RestoreChecks.checkSetting(it.valueType, it.value)
                    }
                }
                routes?.let { RestoreChecks.uniqueIds(it.map { rule -> rule.id }) }
                checkReferences()
            }
        }
    }

    private fun checkReferences() {
        if (profiles == null && rules == null) return
        val ids = if (profiles != null) RestoreChecks.uniqueIds(profiles.map { it.id })
            else SagerDatabase.proxyDao.allIds().toSet()
        if (groups != null) {
            require(ids.containsAll(RestoreChecks.uniqueIds(favorites)))
            val groupIds = RestoreChecks.uniqueIds(groups.map { it.id })
            require(groups.any { it.type == GroupType.BASIC })
            require(profiles!!.all { it.groupId in groupIds })
            groups.forEach {
                require(it.type == GroupType.BASIC ||
                    (it.type == GroupType.SUBSCRIPTION && !it.subscription?.link.isNullOrBlank()))
                require(it.frontProxy == -1L || it.frontProxy in ids)
                require(it.landingProxy == -1L || it.landingProxy in ids)
            }
        }
        val chains = profiles.orEmpty().filter { it.chainBean != null }
            .associate { it.id to it.chainBean!!.proxies.toList() }
        RestoreChecks.checkGraph(ids, chains, (rules ?: SagerDatabase.rulesDao.allRules()).map { it.outbound })
    }

    fun commit() {
        if (profiles == null && rules == null) {
            PublicDatabase.instance.runInTransaction {
                val marks = listOfNotNull(PublicDatabase.kvPairDao[ProfileMarks.FAVORITES],
                    PublicDatabase.kvPairDao[ProfileMarks.RECENT])
                PublicDatabase.kvPairDao.reset()
                PublicDatabase.kvPairDao.insert(requireNotNull(settings) + marks)
            }
            return
        }
        val db = SagerDatabase.instance
        val sql = db.openHelper.writableDatabase
        // Both Room databases use rollback journals. Use SQLite's multi-file commit
        // so a failed settings write or process death cannot leave a partial restore.
        val needsSettingsDb = settings != null || profiles != null
        if (needsSettingsDb) {
            val path = requireNotNull(PublicDatabase.instance.openHelper.writableDatabase.path)
            sql.execSQL("ATTACH DATABASE ? AS restore_settings", arrayOf(path))
        }
        try {
            if (needsSettingsDb) {
                sql.requireRollbackJournal("main")
                sql.requireRollbackJournal("restore_settings")
            }
            db.runInTransaction {
                checkReferences()
                if (profiles != null) {
                    db.proxyDao().reset()
                    db.groupDao().reset()
                    db.groupDao().insert(requireNotNull(groups))
                    db.proxyDao().insert(profiles)
                }
                if (rules != null) {
                    db.rulesDao().reset()
                    db.rulesDao().insert(rules)
                }
                if (settings != null) {
                    sql.execSQL("DELETE FROM restore_settings.KeyValuePair WHERE `key` NOT IN (?, ?)",
                        arrayOf(ProfileMarks.FAVORITES, ProfileMarks.RECENT))
                    sql.compileStatement(
                        "INSERT INTO restore_settings.KeyValuePair (`key`, valueType, value) VALUES (?, ?, ?)"
                    ).use { statement ->
                        for (row in settings) {
                            statement.bindString(1, row.key)
                            statement.bindLong(2, row.valueType.toLong())
                            statement.bindBlob(3, row.value)
                            statement.executeInsert()
                        }
                    }
                }
                // Replacing profiles may re-use unrelated IDs. Keep this in the same commit.
                if (profiles != null) {
                    sql.execSQL("DELETE FROM restore_settings.KeyValuePair WHERE `key` IN (?, ?)",
                        arrayOf(ProfileMarks.FAVORITES, ProfileMarks.RECENT))
                    if (favorites.isNotEmpty()) {
                        sql.execSQL("INSERT INTO restore_settings.KeyValuePair (`key`, valueType, value) VALUES (?, ?, ?)",
                            arrayOf(ProfileMarks.FAVORITES, KeyValuePair.TYPE_STRING, favorites.joinToString(",").toByteArray()))
                    }
                }
            }
        } finally {
            if (needsSettingsDb) sql.execSQL("DETACH DATABASE restore_settings")
        }
    }

    private fun SupportSQLiteDatabase.requireRollbackJournal(schema: String) {
        query("PRAGMA $schema.journal_mode").use {
            check(it.moveToFirst() && it.getString(0).lowercase() in setOf("truncate", "delete", "persist"))
        }
    }
}
