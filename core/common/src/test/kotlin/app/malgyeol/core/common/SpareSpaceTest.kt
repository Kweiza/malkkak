package app.malgyeol.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpareSpaceTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { folder.root.resolve("spare") }
    private var free = Long.MAX_VALUE
    private val spare by lazy { SpareSpace(file) { free } }

    @Test
    fun `넉넉할 때 잡아 두고, 모자라면 열 때 반, 적지 못했을 때 나머지를 내놓는다`() {
        spare.take()
        assertThat(file.length()).isEqualTo(SpareSpace.BYTES)
        free = 0
        spare.releaseForOpening()
        assertThat(file.length()).isEqualTo(SpareSpace.BYTES / 2)
        spare.releaseForOpening() // 비우지 못한 채 다시 켰다. 열 자리를 또 주고, 휴지통을 비울 자리도 남긴다.
        assertThat(file.length()).isEqualTo(SpareSpace.BYTES / 4)
        assertThat(spare.release()).isTrue()
        assertThat(file.length()).isEqualTo(0)
        assertThat(spare.release()).isFalse()
    }

    @Test
    fun `빈 공간이 있으면 내놓지 않는다`() {
        spare.take()
        spare.releaseForOpening()
        assertThat(spare.release()).isFalse()
        assertThat(file.length()).isEqualTo(SpareSpace.BYTES)
    }

    @Test
    fun `넉넉해진 뒤에만 다시 잡고, 잡아 둔 적이 없으면 내놓을 것도 없다`() {
        free = SpareSpace.ROOMY_BYTES - 1
        spare.take()
        assertThat(file.exists()).isFalse()
        free = 0
        assertThat(spare.release()).isFalse()
        free = SpareSpace.ROOMY_BYTES
        spare.take()
        assertThat(file.length()).isEqualTo(SpareSpace.BYTES)
    }
}
