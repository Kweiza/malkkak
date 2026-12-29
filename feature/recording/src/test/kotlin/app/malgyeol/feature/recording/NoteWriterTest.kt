package app.malgyeol.feature.recording

import android.database.SQLException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteWriterTest {
    @Test
    fun `적는 중인 메모와 기다리는 사이에 시킨 메모까지 다 적은 뒤에 끝난다`() = runTest {
        val notes = NoteWriter(backgroundScope)
        val disk = CompletableDeferred<Unit>()
        val written = mutableListOf<String>()
        notes.write { throw SQLException("꽉 찼다") } // 하나가 실패해도 나머지는 적는다.
        notes.write {
            disk.await()
            written += "적는 중이던 것"
            notes.write { delay(100); written += "그 사이의 것" }
        }

        val settled = launch { notes.settle() }
        runCurrent()
        assertThat(settled.isCompleted).isFalse()

        disk.complete(Unit)
        settled.join()
        assertThat(written).containsExactly("적는 중이던 것", "그 사이의 것").inOrder()
    }
}
