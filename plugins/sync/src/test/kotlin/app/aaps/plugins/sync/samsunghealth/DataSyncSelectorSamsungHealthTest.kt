package app.aaps.plugins.sync.samsunghealth

import android.content.Context
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.sync.NsClient
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.Preferences
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthDataReadCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthPermissionCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthSDKInterface
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthData
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.kotlin.any

class DataSyncSelectorSamsungHealthTest : TestBase() {

    @Mock lateinit var context: Context
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var activePlugin: ActivePlugin
    @Mock lateinit var samsungHealthSDK: SamsungHealthSDKInterface
    @Mock lateinit var syncState: SamsungHealthSyncState
    @Mock lateinit var nsClient: NsClient

    private lateinit var selector: DataSyncSelectorSamsungHealth
    private var records: List<SamsungHealthData> = emptyList()

    @BeforeEach
    fun prepare() {
        selector = DataSyncSelectorSamsungHealth(context, aapsLogger, rxBus, preferences, dateUtil, activePlugin, samsungHealthSDK, syncState)
        `when`(samsungHealthSDK.isSamsungHealthAvailable()).thenReturn(true)
        `when`(preferences.get(BooleanKey.SamsungHealthUploadHeartRate)).thenReturn(true)
        `when`(activePlugin.activeNsClient).thenReturn(nsClient)
        doAnswer {
            it.getArgument<SamsungHealthPermissionCallback>(2).onPermissionsGranted(listOf(SamsungHealthDataType.HEART_RATE))
            null
        }.`when`(samsungHealthSDK).requestPermissions(any(), isNull(), any())
        doAnswer {
            it.getArgument<SamsungHealthDataReadCallback>(3).onDataRead(SamsungHealthDataType.HEART_RATE, records)
            null
        }.`when`(samsungHealthSDK).readDataWithTimeRange(
            any(), any(), any(), any()
        )
    }

    private suspend fun uploadWithResults(vararg results: Boolean) {
        val pendingResults = results.toMutableList()
        `when`(nsClient.nsAdd(anyString(), any<DataSyncSelector.DataPair>(), anyString(), isNull()))
            .thenAnswer { pendingResults.removeAt(0) }
        selector.doUpload()
    }

    private fun reading(timestamp: Long, endTime: Long? = null) =
        SamsungHealthData(SamsungHealthDataType.HEART_RATE, timestamp, 72.0, endTime = endTime)

    @Test
    fun rejectedUploadDoesNotAdvanceCursor() = runTest {
        records = listOf(reading(1000), reading(2000))

        uploadWithResults(false)

        verify(syncState, never()).setLastSyncTimestamp(any(), org.mockito.ArgumentMatchers.anyLong())
        verify(nsClient, times(1)).nsAdd(anyString(), any(), anyString(), isNull())
    }

    @Test
    fun laterSuccessfulRecordCannotSkipFailedRecord() = runTest {
        records = listOf(reading(1000), reading(2000), reading(3000))

        uploadWithResults(true, false)

        verify(syncState).setLastSyncTimestamp(SamsungHealthDataType.HEART_RATE, 1000)
        verify(nsClient, times(2)).nsAdd(anyString(), any(), anyString(), isNull())
    }

    @Test
    fun onlyCompleteTimestampGroupsAdvanceCursor() = runTest {
        records = listOf(reading(1000), reading(1000), reading(2000))

        uploadWithResults(true, false)

        verify(syncState, never()).setLastSyncTimestamp(any(), org.mockito.ArgumentMatchers.anyLong())
    }

    @Test
    fun durationDoesNotSkipRecordsStartingBeforeItsEnd() = runTest {
        records = listOf(reading(1000, endTime = 5000), reading(2000))

        uploadWithResults(true, true)

        verify(syncState).setLastSyncTimestamp(SamsungHealthDataType.HEART_RATE, 2000)
        assertThat(selector.queueSize()).isEqualTo(0)
    }
}
