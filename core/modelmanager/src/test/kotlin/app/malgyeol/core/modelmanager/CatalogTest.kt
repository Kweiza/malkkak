package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelSpec
import app.malgyeol.core.modelmanager.files.PartialFile
import app.malgyeol.core.modelmanager.source.ByteSource
import app.malgyeol.core.modelmanager.source.FileByteSource
import app.malgyeol.core.modelmanager.source.RebuiltByteSource
import app.malgyeol.core.modelmanager.source.RecipeStep
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test

class CatalogTest {
    private val catalog = ModelCatalog.bundled("SM8650", canTranscribe = true)

    private fun lock(path: String): JsonObject = Json.parseToJsonElement(File("../../scripts/$path").readText()).jsonObject

    private val contexts = lock("npu/context.lock.json")

    /** 받을 수 있는 것만. 만들기만 하고 올리지 않은 칩은 revision 이 비어 있다. */
    private val uploadedChips = contexts.getValue("chips").jsonObject.mapValues { it.value.jsonObject }
        .filterValues { it.getValue("revision") !is JsonNull }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test
    fun `앱의 목록은 저장소에 고정한 revision, 해시와 같다`() {
        val asr = lock("asr/assets.lock.json")
        for ((id, group) in mapOf(ModelId.ASR_F16 to "gguf-f16", ModelId.ASR_Q8 to "gguf-q8")) {
            val pinned = asr.getValue(group).jsonObject
            val model = catalog.find(id)
            assertThat("https://huggingface.co/${model.repository}").isEqualTo(pinned.text("url"))
            assertThat(model.revision).isEqualTo(pinned.text("revision"))
            assertThat(model.license).isEqualTo(pinned.text("license"))
            assertThat(model.file.sha256).isEqualTo(pinned.getValue("files").jsonObject.text(model.file.name))
        }
        val pinned = lock("diar/assets.lock.json").getValue("model").jsonObject
        val model = catalog.find(ModelId.DIARIZATION)
        assertThat(model.repository).isEqualTo(pinned.text("repo"))
        assertThat(model.revision).isEqualTo(pinned.text("revision"))
        assertThat(model.license).isEqualTo(pinned.text("license"))
        val recipe = checkNotNull(model.recipe)
        assertThat(recipe.sha256).isEqualTo(pinned.getValue("files").jsonObject.text(recipe.name))
    }

    @Test
    fun `모든 모델이 한 번씩 있고, 크기만으로 서로 가를 수 있다`() {
        assertThat(catalog.models.map(ModelSpec::id)).containsExactlyElementsIn(ModelId.entries)
        val sizes = catalog.models.flatMap { listOfNotNull(it.file.size, it.recipe?.size) }
        assertThat(sizes).containsNoDuplicates()
    }

    @Test
    fun `NPU 모델은 올린 파일 하나를 받아 고정한 파일들로 나눠 둔다`() {
        for ((soc, pinned) in uploadedChips) {
            val model = ModelCatalog.bundled(soc, canTranscribe = true).find(ModelId.NPU_ENCODER)
            assertThat("https://huggingface.co/${model.repository}").isEqualTo(pinned.text("url"))
            assertThat(model.revision).isEqualTo(pinned.text("revision"))
            assertThat(model.license).isEqualTo(contexts.text("license"))
            assertThat(model.soc).isEqualTo(soc)
            assertThat(model.isMeasured).isEqualTo(pinned.text("measured").toBooleanStrict())
            val bundle = pinned.getValue("bundle").jsonObject
            assertThat(model.file.name).isEqualTo(bundle.text("name"))
            assertThat(model.file.sha256).isEqualTo(bundle.text("sha256"))
            assertThat(model.parts.map { it.name }).containsExactlyElementsIn(pinned.getValue("files").jsonObject.keys).inOrder()
            // 엔진이 찾는 이름이다(native/npu 의 find_parts).
            assertThat(model.parts.map { it.name }.toSet())
                .isEqualTo((0..7).flatMap { listOf("part${it}_ctx.onnx", "part${it}_ctx_qnn.bin") }.toSet())
        }
        assertThat(uploadedChips.keys).contains("SM8650")
    }

    @Test
    fun `맞는 NPU 모델이 없거나 아직 올리지 않은 칩에는 나머지만 보인다`() {
        for (soc in contexts.getValue("chips").jsonObject.keys - uploadedChips.keys + "MT6989" + "unknown") {
            assertThat(ModelCatalog.bundled(soc, canTranscribe = true).models.map(ModelSpec::id))
                .containsExactlyElementsIn(ModelId.entries - ModelId.NPU_ENCODER)
        }
    }

    @Test
    fun `전사를 못 하는 휴대폰에서는 쓸 수 있는 모델이 없다`() {
        assertThat(catalog.models.filter(ModelSpec::isUsable).map(ModelSpec::id)).containsExactlyElementsIn(ModelId.entries - ModelId.ASR_F16)
        val none = ModelCatalog.bundled("SM8650", canTranscribe = false)
        assertThat(none.models.filter(ModelSpec::isUsable)).isEmpty()
        // 전에 설치한 것을 지울 수 있게 목록에는 남긴다.
        assertThat(none.models.map(ModelSpec::id)).containsExactlyElementsIn(ModelId.entries)
    }

    @Test
    fun `자리를 옮기는 조립법은 어디서 끊어 읽어도 같다`() {
        val origin = ByteArray(200) { it.toByte() }
        val steps = listOf(
            RecipeStep(bytes = Base64.getEncoder().encodeToString("머리".toByteArray())),
            RecipeStep(from = 100, count = 40),
            RecipeStep(from = 10, count = 24, swap = listOf(2, 2, 3)),
            RecipeStep(from = 60, count = 7),
        )
        val swapped = listOf(0, 3, 1, 4, 2, 5, 6, 9, 7, 10, 8, 11).flatMap { listOf(10 + it * 2, 11 + it * 2) }
        val expected = "머리".toByteArray() + origin.copyOfRange(100, 140) +
            swapped.map(Int::toByte).toByteArray() + origin.copyOfRange(60, 67)
        val file = Files.createTempFile("origin", null).toFile().apply { writeBytes(origin) }
        RebuiltByteSource(FileByteSource(file.inputStream().channel), steps).use { source ->
            assertThat(source.size).isEqualTo(expected.size)
            for (start in expected.indices) {
                for (count in 1..expected.size - start) {
                    val buffer = ByteArray(count + 2)
                    var reported = 0
                    source.read(start.toLong(), buffer, 1, count) { reported += it }
                    assertThat(buffer).isEqualTo(byteArrayOf(0) + expected.copyOfRange(start, start + count) + 0)
                    assertThat(reported).isEqualTo(count)
                }
            }
        }
        file.delete()
    }

    /** 공식 파일이 이 컴퓨터에 있을 때만 돈다. 모든 블록이 PC 에서 정확도를 잰 GGUF 의 해시와 같아야 한다. */
    @Test
    fun `공식 nemo 에서 만든 화자 분리 모델은 변환 스크립트의 결과와 바이트까지 같다`() {
        val spec = catalog.find(ModelId.DIARIZATION)
        val recipe = checkNotNull(spec.recipe)
        val home = System.getenv("MALGYEOL_HOME") ?: "${System.getProperty("user.home")}/Developments/malgyeol"
        val nemo = File(home, "models/nemotron-3-diarization/${recipe.name}")
        assumeTrue("$nemo 이 없다", nemo.length() == recipe.size)
        val origin = CountingSource(FileByteSource(nemo.inputStream().channel))
        RebuiltByteSource.of(origin, recipe).use { source ->
            assertThat(source.size).isEqualTo(spec.file.size)
            val buffer = ByteArray(spec.file.blockSize)
            for (block in 0 until spec.file.blockCount) {
                val length = spec.file.blockLength(block)
                source.read(spec.file.blockStart(block), buffer, 0, length)
                assertThat(PartialFile.sha256(buffer, length)).isEqualTo(spec.file.blockHash(block))
            }
        }
        // 네트워크에서는 읽기 한 번이 요청 한 번이다. 헛읽는 양도 1% 를 넘지 않아야 한다.
        assertThat(origin.reads).isAtMost(100)
        assertThat(origin.bytes).isAtMost(spec.file.size * 101 / 100)
    }

    private class CountingSource(private val source: ByteSource) : ByteSource by source {
        var reads = 0
        var bytes = 0L

        override fun read(offset: Long, into: ByteArray, at: Int, count: Int, onBytes: (Int) -> Unit) {
            reads++
            bytes += count
            source.read(offset, into, at, count, onBytes)
        }
    }
}
