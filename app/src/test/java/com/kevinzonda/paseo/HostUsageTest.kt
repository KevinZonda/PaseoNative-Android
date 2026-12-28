package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.HostUsage
import com.kevinzonda.paseo.core.protocol.HostUsageMode
import com.kevinzonda.paseo.core.protocol.hostUsageMode
import com.kevinzonda.paseo.navigation.navigationQuotas
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HostUsageTest {
    @Test fun selectByCapabilitiesAndNeverExposeAllAccountsToOneAgent() {
        val features = json("providerUsageList" to true)
        val info = json("features" to features)
        assertEquals(HostUsageMode.Providers, info.hostUsageMode())
        assertNull(info.hostUsageMode(agent = true))
        features.put("usageSources", true)
        assertEquals(HostUsageMode.Reports, info.hostUsageMode())
        assertEquals(HostUsageMode.Reports, info.hostUsageMode(agent = true))
        info.put("permissions", JSONArray().put("workspace.read").put("hub.execute"))
        assertNull(info.hostUsageMode())
        assertNull(info.hostUsageMode(agent = true))
        assertNull(Json().hostUsageMode())
    }

    @Test fun oldProviderReportsKeepEveryAccountAndNeverForceRefresh() = runBlocking {
        val reports = HostUsage().load(HostUsageMode.Providers, true, { true }) { type, args ->
            assertEquals("provider.usage.list.request", type)
            assertEquals(0, args.length())
            Json("""{"fetchedAt":"now","providers":[
                {"providerId":"p","displayName":"P (work)","status":"available",
                 "windows":[{"label":"Day","remainingPct":75}],"details":[{"label":"User","value":"me"}]},
                {"providerId":"p","displayName":"P (home)","status":"unavailable","error":"Expired"},
                {"providerId":"q","status":"error","error":"Failed","fetchedAt":"then"}
            ]}""")
        }!!
        assertEquals(3, reports.size)
        assertEquals("P (work)", reports[0].str("sourceLabel"))
        assertEquals("now", reports[0].str("fetchedAt"))
        assertEquals("me", reports[0].obj("report").rows("details").single().str("value"))
        assertEquals(25, navigationQuotas(reports).single().labels.single().used)
        assertEquals("Expired", reports[1].obj("report").obj("problem").str("detail"))
        assertEquals("then", reports[2].str("fetchedAt"))
        assertEquals("Failed", reports[2].obj("report").str("error"))
    }

    @Test fun sharedHostReadCoalescesAndExplicitRefreshBypassesCache() = runBlocking {
        var now = 0L
        val usage = HostUsage { now }
        val requests = mutableListOf<Boolean>()
        suspend fun read(force: Boolean = false) = usage.load(HostUsageMode.Reports, force, { true }) { type, args ->
            assertEquals("usage.list_reports.request", type)
            assertFalse(args.has("agentId"))
            requests += args.getBoolean("forceRefresh")
            yield()
            json("reports" to JSONArray().put(json("id" to "item")))
        }
        val sidebar = async { read() }
        val screen = async { read() }
        assertEquals("item", sidebar.await()!!.single().id)
        assertSame(sidebar.await(), screen.await())
        now = 59999
        read()
        now = 60000
        read()
        read(true)
        usage.invalidate()
        read()
        assertEquals(listOf(false, false, true, false), requests)
    }

    @Test fun disabledAndInvalidatedRequestsDoNotPublishReports() = runBlocking {
        val usage = HostUsage()
        val source = HostUsageMode.Reports
        assertNull(usage.load(source, false, { false }) { _, _ -> error("disabled") })
        assertNull(usage.load(source, false, { true }) { _, _ ->
            usage.invalidate()
            json("reports" to JSONArray().put(json("id" to "stale")))
        })
        assertTrue(usage.load(source, false, { true }) { _, _ ->
            json("reports" to JSONArray())
        }!!.isEmpty())
    }
}
