package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.PluginAccess
import com.kevinzonda.paseo.core.protocol.pluginCatalogSummary
import com.kevinzonda.paseo.core.protocol.redactPluginSecrets
import com.kevinzonda.paseo.core.protocol.singlePlugin
import com.kevinzonda.paseo.feature.tools.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PluginSourcesTest {
    @Test fun permissionsAndFeatureFlagsAreIndependent() {
        val features = json("plugins" to true, "pluginManagement" to true, "pluginGitManagement" to true)
        fun access(vararg permissions: String) =
            PluginAccess(json("features" to features, "permissions" to JSONArray(permissions.toList())))
        val read = access("daemon.read", "workspace.read")
        assertTrue(read.catalog)
        assertTrue(read.browseFolders)
        assertFalse(read.installDirectory)
        assertFalse(read.sourceStatus)
        val admin = access("daemon.manage")
        assertTrue(admin.catalog)
        assertTrue(admin.installDirectory)
        assertTrue(admin.sourceStatus)
        assertFalse(admin.browseFolders)
        assertFalse(admin.installSource)
        features.put("pluginSourceInstallation", true)
        assertTrue(access("daemon.manage").installSource)
        assertFalse(access("workspace.read").catalog)
        assertFalse(access().installSource)
    }

    @Test fun directoryInstallsUseAbsoluteHostPathsAndReviewedIds() {
        assertEquals("D:\\My Plugins\\demo", pluginDirectoryPath("D:/My Plugins/demo"))
        assertEquals("\\\\host\\share\\plugin", pluginDirectoryPath("\\\\host\\share\\plugin"))
        for (path in listOf("~/demo", "./demo", "repo", "/tmp/../other", "/tmp/\ndemo", "")) {
            assertNull(pluginDirectoryPath(path))
        }
        val manifest = json("id" to "manifest-id")
        val op = directoryInstall("/srv/plugin", manifest, "user-id")
        assertEquals("plugin.directory.install.request", op.type)
        assertEquals("/srv/plugin", op.fields.getString("path"))
        assertEquals("user-id", op.fields.id)
        assertTrue(op.detail.contains("manifest-id"))
        assertTrue(op.detail.contains("user-id"))
        assertThrows(IllegalStateException::class.java) {
            op.result(json("plugin" to json("id" to "other")))
        }
        assertEquals("manifest-id", directoryInstall("/srv/plugin", manifest, "").fields.id)
        assertThrows(IllegalArgumentException::class.java) {
            directoryInstall("/srv/plugin", json("id" to "Bad_ID"), "")
        }
    }

    @Test fun sourceInstallPreservesReferencesAndOmitsUnusedOptions() {
        val source = "ssh://git@example.org/team/repo.git:plugins/review"
        val op = sourceInstall(source, "review-2", "releases/stable")
        assertEquals("plugin.source.install.request", op.type)
        assertEquals(source, op.fields.getString("source"))
        assertEquals("review-2", op.fields.id)
        assertEquals("releases/stable", op.fields.getString("ref"))
        val pkg = sourceInstall("npm:@org/plugin@2", "", "")
        assertEquals(1, pkg.fields.length())
        assertThrows(IllegalArgumentException::class.java) {
            sourceInstall(source, "bad/name", "")
        }
    }

    @Test fun protectsCredentialsInInputsErrorsAndSourceStatus() {
        val unsafe = "https://user:pass@host/repo?token=secret"
        assertFalse(validPluginSource(unsafe))
        assertFalse(validPluginSource("https://host/repo?key=secret"))
        assertFalse(validPluginSource("one\nother"))
        assertFalse(validPluginSource("git:\u202esecret"))
        assertTrue(validPluginSource("git@host:team/repo.git"))
        val status = json("source" to "git", "remote" to unsafe, "path" to "/repo",
            "currentCommit" to "abcdef", "latestCommit" to "123456", "updateAvailable" to true)
        val text = pluginSourceDescription(status)
        assertTrue(text.contains("host/repo") && text.contains("123456"))
        for (value in listOf("user", "pass", "secret")) assertFalse(text.contains(value))
        assertFalse(redactPluginSecrets("Authorization: Bearer abc123 api_key=abc123").contains("abc123"))
        assertFalse(redactPluginSecrets("""{"access_token":"abc123","password":"abc123 test"}""").contains("abc123"))
        assertFalse(redactPluginSecrets("Authorization: Basic abc123").contains("abc123"))
    }

    @Test fun catalogKeepsOnlyCompatibilityMetadataAndValidHashes() {
        val hash = "ab".repeat(32)
        val row = json("id" to "test", "clientBundle" to "unsafeJS", "clientBundleHash" to hash,
            "requirements" to json("paseo" to ">=0.4", "app" to ">=1", "other" to "private"))
        val other = json("id" to "other", "clientBundleHash" to "private")
        val summary = pluginCatalogSummary(json("plugins" to JSONArray().put(row).put(other)))
        val rows = summary.rows("plugins")
        assertEquals(hash, rows.first().str("hash"))
        assertEquals(">=1", rows.first().str("app"))
        assertFalse(summary.toString().contains("unsafeJS"))
        assertFalse(summary.toString().contains("private"))
    }

    @Test fun npmInstallationWinsOverLegacySourceAndPreviewsStayScoped() {
        val item = json("id" to "demo", "source" to "directory", "installation" to json(
            "identity" to json("kind" to "npm", "packageName" to "@demo/plugin"), "currentRevision" to "2.0.1"))
        assertEquals("npm", item.pluginSourceKind)
        assertTrue(pluginSourceDescription(item).contains("@demo/plugin"))
        assertTrue(pluginSourceDescription(item).contains("2.0.1"))
        val reply = json("plugins" to JSONArray().put(item))
        assertSame(item, reply.singlePlugin("demo"))
        assertThrows(IllegalStateException::class.java) { reply.singlePlugin("other") }
        reply.getJSONArray("plugins").put(item)
        assertThrows(IllegalStateException::class.java) { reply.singlePlugin("demo") }
        val npm = pluginPreviewRequest("demo", "npm", "3.1.2")
        assertEquals("demo", npm.str("pluginId"))
        assertEquals("3.1.2", npm.obj("target").str("version"))
        assertEquals("v2", pluginPreviewRequest("demo", "git", "v2").obj("target").str("ref"))
        assertFalse(pluginPreviewRequest("demo", "git", "").has("target"))
        assertThrows(IllegalArgumentException::class.java) { pluginPreviewRequest("demo", "directory", "") }
    }
}
