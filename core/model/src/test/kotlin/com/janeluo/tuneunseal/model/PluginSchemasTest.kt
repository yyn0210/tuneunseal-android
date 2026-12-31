package com.janeluo.tuneunseal.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSchemasTest {

    @Test
    fun plugin_id_validation_matches_desktop_rules() {
        assertNull(validatePluginId("ab"))
        assertNull(validatePluginId("sample.plugin"))
        assertNull(validatePluginId("a-b_c.d"))
        assertNull(validatePluginId("0start"))
        assertNull(validatePluginId("a".repeat(40)))
        assertNull(validatePluginId("sample.plugin-2"))

        assertNotNull(validatePluginId(""))
        assertNotNull(validatePluginId("a"))
        assertNotNull(validatePluginId("a".repeat(41)))
        assertNotNull(validatePluginId("Upper"))
        assertNotNull(validatePluginId("-abc"))
        assertNotNull(validatePluginId(".abc"))
        assertNotNull(validatePluginId("ab..cd"))
        assertNotNull(validatePluginId("ab/cd"))
        assertNotNull(validatePluginId("ab\\cd"))
        assertNotNull(validatePluginId("ab cd"))
        assertNotNull(validatePluginId("插件"))
        assertNotNull(validatePluginId("ab\n"))
    }

    @Test
    fun canonical_plugin_ids_trim_drop_invalid_sort_and_dedupe() {
        assertEquals(
            listOf("alpha.one", "beta.two"),
            canonicalPluginIds(listOf(" beta.two ", "alpha.one", "INVALID", "alpha.one", "a", "")),
        )
        assertTrue(canonicalPluginIds(emptyList()).isEmpty())
        assertTrue(canonicalPluginIds(listOf("../evil")).isEmpty())
    }

    @Test
    fun grant_mode_and_defaults_for_permissions() {
        assertEquals(GrantMode.ASK, GrantMode.fromJson("ask"))
        assertEquals(GrantMode.ALLOW, GrantMode.fromJson("allow"))
        assertEquals(GrantMode.DENY, GrantMode.fromJson("deny"))
        assertNull(GrantMode.fromJson("Allow"))
        assertEquals("allow", GrantMode.ALLOW.jsonValue)
        assertEquals(GrantMode.ASK, FileGrant().mode)
        assertTrue(FileGrant().directories.isEmpty())

        val defaults = PluginGrants.defaultsForPermissions(
            networkHosts = listOf("api.example.com", "cdn.example.com"),
            fileReadDeclared = true,
            fileWriteDeclared = false,
        )
        assertEquals(GrantMode.ALLOW, defaults.networkMode("api.example.com"))
        assertEquals(GrantMode.ALLOW, defaults.networkMode("cdn.example.com"))
        assertEquals(GrantMode.DENY, defaults.networkMode("unknown.example.com"))
        assertEquals(GrantMode.ASK, defaults.fileRead.mode)
        assertTrue(defaults.fileRead.directories.isEmpty())
        assertEquals(GrantMode.DENY, defaults.fileWrite.mode)
        assertTrue(defaults.fileWrite.directories.isEmpty())
        assertTrue(PluginGrants().network.isEmpty())
        assertEquals(GrantMode.ASK, PluginGrants().fileRead.mode)
    }

    @Test
    fun normalize_file_grant_drops_directories_unless_allow() {
        val ask = normalizeFileGrant(
            FileGrant(GrantMode.ASK, listOf("/storage/emulated/0/Music")),
        )
        assertEquals(FileGrant(GrantMode.ASK, emptyList()), ask)

        val denied = normalizeFileGrant(
            FileGrant(GrantMode.DENY, listOf("/storage/emulated/0/Music")),
        )
        assertEquals(FileGrant(GrantMode.DENY, emptyList()), denied)

        val allow = normalizeFileGrant(
            FileGrant(
                GrantMode.ALLOW,
                listOf("  /storage/emulated/0/Music  ", "", "  ", "/storage/emulated/0/Music", "/mnt/music"),
            ),
        )
        assertEquals(
            FileGrant(
                GrantMode.ALLOW,
                listOf("/storage/emulated/0/Music", "/mnt/music"),
            ),
            allow,
        )
    }

    @Test
    fun validate_file_grant_matches_desktop_rules() {
        // Undeclared capability cannot be allowed; ask/deny collapse to deny.
        val undeclaredAllow = expectThrows<CoreError.InvalidInput> {
            validateFileGrant(
                "sample.plugin",
                "file_write",
                declared = false,
                grant = FileGrant(GrantMode.ALLOW, listOf("/storage/emulated/0/Music")),
            )
        }
        assertEquals("插件 sample.plugin 未在清单中声明 file_write 权限，不能授权", undeclaredAllow.message)
        assertEquals(
            FileGrant(GrantMode.DENY, emptyList()),
            validateFileGrant("sample.plugin", "file_write", false, FileGrant(GrantMode.ASK, listOf("/mnt"))),
        )
        assertEquals(
            FileGrant(GrantMode.DENY, emptyList()),
            validateFileGrant("sample.plugin", "file_write", false, FileGrant(GrantMode.DENY)),
        )

        // Declared: non-allow modes drop directories.
        assertEquals(
            FileGrant(GrantMode.ASK, emptyList()),
            validateFileGrant("sample.plugin", "file_read", true, FileGrant(GrantMode.ASK, listOf("/mnt"))),
        )
        assertEquals(
            FileGrant(GrantMode.DENY, emptyList()),
            validateFileGrant("sample.plugin", "file_read", true, FileGrant(GrantMode.DENY, listOf("/mnt"))),
        )

        // Allow requires at least one directory.
        val noDirs = expectThrows<CoreError.InvalidInput> {
            validateFileGrant("sample.plugin", "file_read", true, FileGrant(GrantMode.ALLOW, emptyList()))
        }
        assertEquals("插件 sample.plugin 的 file_read 设为 Allow 时至少需要授权一个目录", noDirs.message)

        // At most 32 directories.
        val tooMany = expectThrows<CoreError.InvalidInput> {
            validateFileGrant(
                "sample.plugin",
                "file_read",
                true,
                FileGrant(GrantMode.ALLOW, (0 until 33).map { "/storage/emulated/0/d$it" }),
            )
        }
        assertEquals("插件 sample.plugin 的 file_read 授权目录过多（最多 32 个）", tooMany.message)

        // Valid directories are trimmed, deduplicated and kept in order.
        val normalized = validateFileGrant(
            "sample.plugin",
            "file_read",
            true,
            FileGrant(
                GrantMode.ALLOW,
                listOf("  /storage/emulated/0/Music  ", "/storage/emulated/0/Music", "/mnt/media"),
            ),
        )
        assertEquals(
            FileGrant(GrantMode.ALLOW, listOf("/storage/emulated/0/Music", "/mnt/media")),
            normalized,
        )

        // Invalid directory error is wrapped with field and raw value.
        val bad = expectThrows<CoreError.InvalidInput> {
            validateFileGrant(
                "sample.plugin",
                "file_read",
                true,
                FileGrant(GrantMode.ALLOW, listOf("relative/dir")),
            )
        }
        assertEquals("file_read 授权目录无效（relative/dir）：必须是绝对路径", bad.message)
    }

    @Test
    fun grant_directory_accepts_absolute_paths_and_android_tree_uris() {
        assertEquals("/storage/emulated/0/Music", validateGrantDirectory("  /storage/emulated/0/Music  "))
        assertEquals(
            "content://com.example.docs/tree/music",
            validateGrantDirectory("content://com.example.docs/tree/music"),
        )
        assertEquals(
            "content://com.example.docs/tree/music%2Fsub",
            validateGrantDirectory("content://com.example.docs/tree/music%2Fsub"),
        )

        assertEquals("路径不能为空", expectThrows<CoreError.InvalidInput> {
            validateGrantDirectory("   ")
        }.message)
        assertEquals("必须是绝对路径", expectThrows<CoreError.InvalidInput> {
            validateGrantDirectory("Music/Sub")
        }.message)
        assertEquals("路径不能包含 ..", expectThrows<CoreError.InvalidInput> {
            validateGrantDirectory("/storage/emulated/0/Music/../Secret")
        }.message)
        assertEquals("路径不能包含控制字符或空字符", expectThrows<CoreError.InvalidInput> {
            validateGrantDirectory("/storage/emulated/0/Mu\nsic")
        }.message)
        val tooLong = expectThrows<CoreError.InvalidInput> {
            validateGrantDirectory("/" + "a".repeat(1024))
        }
        assertEquals("路径过长（最多 1024 个字符）", tooLong.message)
        assertEquals(MAX_GRANT_DIR_CHARS, 1024)
        assertTrue(PlaylistLogic.charCount("a".repeat(1024)) == MAX_GRANT_DIR_CHARS)
    }

    @Test
    fun config_field_kinds_match_desktop_subset() {
        assertEquals(
            listOf("string", "number", "boolean", "enum", "path", "secret"),
            ConfigFieldKind.entries.map { it.jsonValue },
        )
        assertEquals(ConfigFieldKind.SECRET, ConfigFieldKind.fromJson("secret"))
        assertNull(ConfigFieldKind.fromJson("object"))
        assertEquals(64, MAX_CONFIG_PROPERTIES)
        assertEquals(512 * 1024, MAX_CONFIG_JSON_BYTES)
        assertFalse(ConfigFieldKind.entries.isEmpty())
    }
}
