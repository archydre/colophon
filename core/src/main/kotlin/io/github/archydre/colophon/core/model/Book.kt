package io.github.archydre.colophon.core.model

import io.github.archydre.colophon.core.util.rx
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.util.Base64

/*
 * The book's intermediate model: the single source of truth for every output format.
 *
 * All text here is already escaped *inline HTML* (it may contain <i>, <b>, <abbr>, <a>), ready to go
 * into XHTML. `book.json` is its serialization; it can be edited by hand and rebuilt.
 */

val FRONT_KINDS = setOf("dedication", "epigraph", "foreword", "preface", "introduction", "acknowledgments", "prologue-front")
val BACK_KINDS = setOf("afterword", "appendix", "glossary", "bibliography", "endnotes", "acknowledgments-back")
val BODY_KINDS = setOf("part", "chapter", "prologue", "epilogue", "interlude")
val ALL_KINDS = FRONT_KINDS + BACK_KINDS + BODY_KINDS

/** A content block inside a section. `kind`: p | quote | break | figure | heading | verse. */
@Serializable
data class Block(
    val kind: String,
    val html: String = "",
    val src: String = "",
    val alt: String = "",
    val page: Int = 0,
    val centered: Boolean = false,
)

private val ROMAN = Regex("[IVXLCDM]+")

@Serializable
data class Section(
    var kind: String = "chapter",
    var title: String = "",
    var label: String = "",
    var number: String = "",
    var blocks: MutableList<Block> = mutableListOf(),
    var children: MutableList<Section> = mutableListOf(),
    var page: Int = 0,
    var id: String = "",
) {
    val isRoman: Boolean get() = number.isNotEmpty() && ROMAN.matches(number)

    /** Table-of-contents label, SE style: "IV: The Red Room". */
    fun tocLabel(): String {
        val num = number
        if (num.isNotEmpty() && title.isNotEmpty()) return "$num: $title"
        if (num.isNotEmpty()) return if (label.isNotEmpty() && !isRoman) "$label $num".trim() else num
        return title.ifEmpty { kind.replaceFirstChar { it.uppercase() } }
    }
}

@Serializable
data class Note(
    val id: Int,
    val html: String,
    @SerialName("ref_file") var refFile: String = "",
)

object Base64Bytes : KSerializer<ByteArray> {
    override val descriptor = PrimitiveSerialDescriptor("Base64Bytes", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ByteArray) = encoder.encodeString(Base64.getEncoder().encodeToString(value))
    override fun deserialize(decoder: Decoder): ByteArray = Base64.getDecoder().decode(decoder.decodeString())
}

object ImagesSerializer : KSerializer<MutableMap<String, ByteArray>> {
    private val delegate = MapSerializer(String.serializer(), Base64Bytes)
    override val descriptor = delegate.descriptor
    override fun serialize(encoder: Encoder, value: MutableMap<String, ByteArray>) = delegate.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): MutableMap<String, ByteArray> = LinkedHashMap(delegate.deserialize(decoder))
}

@Serializable
class Book(
    var title: String = "Untitled",
    var subtitle: String = "",
    var author: String = "Unknown",
    var lang: String = "en-US",
    var description: String = "",
    var subjects: MutableList<String> = mutableListOf(),
    var publisher: String = "",
    var year: String = "",
    var rights: String = "",
    @SerialName("public_domain") var publicDomain: Boolean = false,
    var fiction: Boolean? = null,
    var source: String = "",
    var sections: MutableList<Section> = mutableListOf(),
    var notes: MutableList<Note> = mutableListOf(),
    @Serializable(with = ImagesSerializer::class)
    var images: MutableMap<String, ByteArray> = LinkedHashMap(),
    @SerialName("cover_image") @Serializable(with = Base64Bytes::class)
    var coverImage: ByteArray? = null,
    var report: MutableList<String> = mutableListOf(),
    @SerialName("first_publication") var firstPublication: String = "",
) {
    fun allSections(): List<Section> = sections.flatMap { listOf(it) + it.children }

    fun wordCount(): Int = allSections().sumOf { s -> s.blocks.sumOf { wordsIn(it.html) } }

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        val JSON = Json {
            prettyPrint = true
            prettyPrintIndent = " "
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = true
        }

        fun fromJson(text: String): Book = JSON.decodeFromString(serializer(), text)

        private val WORDS = rx("\\S+")
        fun wordsIn(html: String): Int = WORDS.findAll(TAG.replace(html, " ")).count()
        private val TAG = Regex("<[^>]+>")
    }
}
