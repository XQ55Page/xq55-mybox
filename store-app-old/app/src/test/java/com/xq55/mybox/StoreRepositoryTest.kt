package com.xq55.mybox

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.io.File

/** The store index parser, the https rule, and the checks on a downloaded APK. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoreRepositoryTest {

    private val goodSha = "a".repeat(64)

    private fun entry(pkg: String = "com.xq55.test", url: String = "https://github.com/XQ55Page/xq55-mybox/releases/download/t/app.apk") =
        JSONObject().put("packageName", pkg).put("name", "XQ55 Test").put("versionCode", 3).put("versionName", "1.2")
            .put("apkUrl", url).put("size", 1000)

    private fun index(vararg entries: JSONObject) = JSONObject().put("apps", JSONArray(entries.toList())).toString()

    @Test fun currentIndexParsesEveryEntry() {
        val file = File("../../repo/apps.json")
        val raw = JSONObject(file.readText()).getJSONArray("apps")
        val apps = StoreRepository.parse(file.readText())
        assertEquals(raw.length(), apps.size)
        assertTrue(apps.all { it.apkUrl.startsWith("https://") && it.versionCode > 0 })
        val comingSoon = JSONArray(File("../../repo/coming-soon.json").readText())
        for (i in 0 until comingSoon.length()) {
            val app = apps.single { it.packageName == comingSoon.getString(i) }
            assertFalse("${app.packageName} must not be available", app.available)
        }
    }

    @Test fun unsafeOrDamagedEntriesAreLeftOut() {
        val apps = StoreRepository.parse(index(
            entry("com.xq55.good"),
            entry("com.xq55.plain", url = "http://example.com/app.apk"),
            entry("com.xq55.relative", url = "/app.apk"),
            entry("../../evil"),
            entry("nodots"),
            entry("com.xq55.noversion").apply { remove("versionCode") },
            entry("com.xq55.nourl").apply { remove("apkUrl") },
            JSONObject().put("name", "no package"),
        ))
        assertEquals(listOf("com.xq55.good"), apps.map { it.packageName })
        assertTrue(StoreRepository.parse("{}").isEmpty())
    }

    @Test fun sha256IsKeptOrTheEntryRejected() {
        val apps = StoreRepository.parse(index(
            entry("com.xq55.none"),
            entry("com.xq55.nullsha").put("sha256", JSONObject.NULL),
            entry("com.xq55.upper").put("sha256", goodSha.uppercase()),
            entry("com.xq55.short").put("sha256", "abc123"),
            entry("com.xq55.nothex").put("sha256", "z".repeat(64)),
            entry("com.xq55.number").put("sha256", 12345),
        ))
        assertEquals(listOf("com.xq55.none", "com.xq55.nullsha", "com.xq55.upper"), apps.map { it.packageName })
        assertNull(apps[0].sha256)
        assertNull(apps[1].sha256)
        assertEquals(goodSha, apps[2].sha256)
    }

    @Test fun comingSoonIsNotOffered() {
        val apps = StoreRepository.parse(index(entry("com.xq55.soon").put("available", false), entry("com.xq55.ready")))
        assertFalse(apps[0].available)
        assertTrue(apps[1].available)
        val status = StoreRepository.withStatus(RuntimeEnvironment.getApplication(), apps).map { it.status }
        assertEquals(listOf(AppStatus.COMING_SOON, AppStatus.NOT_INSTALLED), status)
    }

    @Test fun betaIsOfferedWithItsBadge() {
        val apps = StoreRepository.parse(index(entry("com.xq55.beta").put("beta", true), entry("com.xq55.ready")))
        assertTrue(apps[0].beta && apps[0].available)
        assertFalse(apps[1].beta)
    }

    @Test fun lastListIsKeptOnThePhone() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(StoreRepository.savedIndex(context).isEmpty())
        StoreRepository.saveIndex(context, index(entry("com.xq55.one"), entry("com.xq55.two")))
        assertEquals(listOf("com.xq55.one", "com.xq55.two"), StoreRepository.savedIndex(context).map { it.packageName })
        StoreRepository.saveIndex(context, "{ damaged")
        assertTrue(StoreRepository.savedIndex(context).isEmpty())
    }

    @Test fun appsWithAnUpdateComeFirst() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        listOf("com.xq55.b" to 3, "com.xq55.c" to 2, "com.xq55.e" to 1).forEach { (pkg, code) ->
            @Suppress("DEPRECATION")
            shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = pkg; versionCode = code })
        }
        val apps = StoreRepository.parse(index(*"abcde".map { entry("com.xq55.$it") }.toTypedArray()))
        assertEquals(listOf("c", "e", "a", "b", "d"), StoreRepository.updatesFirst(context, apps).map { it.packageName.takeLast(1) })
    }

    @Test fun whatsNewLeavesOutTheVersionInFront() {
        fun news(text: String) = StoreRepository.parse(index(entry().put("changelog", text))).single().whatsNew("en")
        assertEquals("Menus aligned", news("XQ55 Test 1.2: menus aligned"))
        assertEquals("Menus aligned", news("1.2: menus aligned"))
        assertEquals("1.20: other", news("1.20: other"))
        assertEquals("Panel cells, version 1.2", news("Panel cells, version 1.2"))
        assertEquals("", news(""))
    }

    @Test fun whatsNewFollowsTheLanguage() {
        val both = StoreRepository.parse(index(entry().put("changelog", "1.2: menus aligned").put("changelogAr", "1.2: محاذاة القوائم"))).single()
        assertEquals("محاذاة القوائم", both.whatsNew("ar"))
        assertEquals("Menus aligned", both.whatsNew("en"))
        val english = StoreRepository.parse(index(entry().put("changelog", "1.2: menus aligned"))).single()
        assertEquals("Menus aligned", english.whatsNew("ar"))
    }

    @Test fun httpsOnly() {
        assertTrue(StoreRepository.isHttps("https://raw.githubusercontent.com/XQ55Page/xq55-mybox/main/repo/apps.json"))
        assertFalse(StoreRepository.isHttps("http://raw.githubusercontent.com/apps.json"))
        assertFalse(StoreRepository.isHttps("ftp://example.com/a.apk"))
        assertFalse(StoreRepository.isHttps("file:///sdcard/a.apk"))
        assertFalse(StoreRepository.isHttps("/repo/apps.json"))
        assertFalse(StoreRepository.isHttps(""))
    }

    private fun refused(block: () -> Unit) {
        try { block(); fail("accepted") } catch (_: VerificationException) {}
    }

    @Test fun downloadedFileMatchesIndex() {
        val app = StoreRepository.parse(index(entry().put("sha256", goodSha))).single()
        Installer.checkFile(app, 1000, goodSha)
        refused { Installer.checkFile(app, 999, goodSha) }
        refused { Installer.checkFile(app, 1000, "b".repeat(64)) }
        // Without size and SHA-256 in the index only the APK checks remain.
        Installer.checkFile(app.copy(size = 0, sha256 = null), 5, "c".repeat(64))
    }

    @Test fun apkMustBeTheIndexedPackageSignedByTheStore() {
        val app = StoreRepository.parse(index(entry())).single()
        refused { Installer.checkArchive(app, null) }
        refused { Installer.checkArchive(app, PackageInfo().apply { packageName = "com.other.app" }) }
        refused { Installer.checkArchive(app, PackageInfo().apply { packageName = app.packageName }) } // unsigned
    }

    @Config(sdk = [29, 34])
    @Test fun apkSignedWithAnotherKeyIsRefused() {
        val app = StoreRepository.parse(index(entry())).single()
        val signing = Shadow.newInstanceOf(SigningInfo::class.java)
        shadowOf(signing).setSignatures(arrayOf(Signature(ByteArray(64) { it.toByte() })))
        assertEquals(1, signing.signingCertificateHistory.size) // refused for the key, not for having none
        refused { Installer.checkArchive(app, PackageInfo().apply { packageName = app.packageName; signingInfo = signing }) }
    }

    /** An app raised to a newer Android stays as it is on an older phone: no update is offered, by hand or in the background. */
    @Config(sdk = [29])
    @Test fun noUpdateThatThePhoneCannotInstall() {
        val ctx = RuntimeEnvironment.getApplication()
        val app = StoreRepository.parse(index(entry().put("minSdk", 30))).single()
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply { packageName = app.packageName; longVersionCode = 1 })
        assertEquals(AppStatus.INCOMPATIBLE, StoreRepository.withStatus(ctx, listOf(app)).single().status)
        assertEquals(AppStatus.UPDATE_AVAILABLE, StoreRepository.withStatus(ctx, listOf(app.copy(minSdk = 29))).single().status)
    }
}
