package app.parley.core

/**
 * The languages Parley can transcribe on the phone. This list is the only place that knows them: setup, settings, downloads,
 * credits, the choice between languages within a call and the instructions for Gemini all read it. A new one of a kind in
 * [ModelType] needs nothing but an entry here: see docs/LANGUAGES.md.
 */
object CallLanguages {
    val ALL: List<CallLanguage> = listOf(
        CallLanguage(
            "en",
            SpeechModelInfo(
                id = "parakeet-tdt-110m-en", type = ModelType.NEMO_TRANSDUCER, folder = "parakeet-tdt-110m-en",
                name = "Parakeet TDT 110M", author = "NVIDIA, converted by sherpa-onnx", source = "https://huggingface.co/nvidia/parakeet-tdt_ctc-110m",
                licence = Licence.CC_BY_4,
                // Byte for byte what sherpa-onnx publishes, which is packed in one archive.
                files = huggingFace("punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8", "66a4fa70643dc7ce25c9b38b2f87e1b35ddad33d").run {
                    TransducerFiles(
                        encoder = file("encoder.int8.onnx", 131113202, "0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657"),
                        decoder = file("decoder.int8.onnx", 3955863, "f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19"),
                        joiner = file("joiner.int8.onnx", 1411403, "bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6"),
                        tokens = file("tokens.txt", 9953, "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10"),
                    )
                },
                evidence = Evidence(
                    script = listOf('a'..'z', 'A'..'Z'), rate = .18, common = 3.17, bias = -5.76,
                    commonWords = (
                        "the be to of and a in that have i it for not on with he as you do at this but his by from they we say her she or " +
                            "an will my one all would there their what so up out if about who get which go me when make can like time no just " +
                            "him know take into your good some could them see other than then now only come its over think also back after " +
                            "use two how our work first well way even want because any these give day most us is are was were been has had " +
                            "did does am im dont thats youre yeah yes okay ok oh um uh right really very here where why more got going gonna"
                        ).split(' ').toSet(),
                ),
            ),
        ),
        CallLanguage(
            "he",
            SpeechModelInfo(
                // Its files have always been in the main folder, where people who use Parley already have them.
                id = "zipformer2-66m-streaming-he", type = ModelType.ZIPFORMER2_STREAMING, folder = "",
                name = "zipformer2-66m-streaming-he", author = "Yakov Kolani, trained on ivrit.ai data",
                source = "https://huggingface.co/ivrit-ai/zipformer2-66m-streaming-he", licence = Licence.CC_BY_4,
                files = huggingFace("ivrit-ai/zipformer2-66m-streaming-he", "ee769a2a13b887f91572eec349458bfb0fe79e7a", "sherpa-onnx/").run {
                    TransducerFiles(
                        encoder = file("encoder.int8.onnx", 70478964, "6c6febcb74a09435315a1d872a6539f6e7fc2c333533f14c74edc0e85c49ffcd"),
                        decoder = file("decoder.int8.onnx", 1049105, "feb03e7c8aa761593a9284a6fa1e91259be3702de75f630062256c1a59c5a906"),
                        joiner = file("joiner.int8.onnx", 771805, "1d2c6d8e6dabc5eb52de52e95718e9bdfbffbfe7ead3808fb5ffd74e83bd9cae"),
                        tokens = file("tokens.txt", 17086, "e4ebb5e72a6aeef47437a55fa2308ebbedb7c51c557de7a89bf965c23ea9af4a"),
                    )
                },
                evidence = Evidence(script = listOf('א'..'ת'), sure = 2.12, foreign = -3.54, rate = .15),
            ),
        ),
    )

    /** Tells voices apart. Needed whatever the language. The release tag really is spelled that way. */
    val VOICES = ModelFile(
        "campplus.onnx",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/" +
            "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
        28281165, "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b",
    )

    /** In the order of [ALL]. A code that this version does not know is left out. */
    fun of(codes: Set<String>): List<CallLanguage> = ALL.filter { it.code in codes }

    /** One for each model: languages may share one. */
    fun models(codes: Set<String>): List<SpeechModelInfo> = of(codes).map { it.model }.distinctBy { it.id }

    /** Everything that has to be on the phone. */
    fun files(codes: Set<String>): List<ModelFile> = models(codes).flatMap { it.files.all } + VOICES

    fun bytes(codes: Set<String>): Long = files(codes).sumOf { it.bytes }
}

/** [code] is its ISO 639 code, from which Android knows its name in every language. */
class CallLanguage(val code: String, val model: SpeechModelInfo)

/** A file to download from a fixed revision. [path] is its place among the models on the phone. */
class ModelFile(val path: String, val url: String, val bytes: Long, val sha256: String)

/** What the app can run. A new kind needs code in :speech; another model of these kinds needs none. */
enum class ModelType {
    /** An icefall Zipformer2 transducer that hears a call as it goes. */
    ZIPFORMER2_STREAMING,
    /** A NeMo transducer (Parakeet, FastConformer). It gets a few seconds of speech at a time, because its memory grows with length. */
    NEMO_TRANSDUCER,
}

class TransducerFiles(val encoder: ModelFile, val decoder: ModelFile, val joiner: ModelFile, val tokens: ModelFile) {
    val all get() = listOf(encoder, decoder, joiner, tokens)
}

/** [id] is written into transcripts, so it never changes. [name] and [author] are the credit. */
class SpeechModelInfo(
    val id: String, val type: ModelType, folder: String, val name: String, val author: String, val source: String, val licence: Licence,
    files: TransducerFiles, val evidence: Evidence,
) {
    val files = if (folder.isEmpty()) files else {
        fun ModelFile.inFolder() = ModelFile("$folder/$path", url, bytes, sha256)
        files.run { TransducerFiles(encoder.inFolder(), decoder.inFolder(), joiner.inFolder(), tokens.inFolder()) }
    }
}

/** The licences a model may have here: they allow anybody to download and use it, also commercially. */
enum class Licence(val title: String, val url: String) {
    CC_BY_4("CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"),
    APACHE_2("Apache 2.0", "https://www.apache.org/licenses/LICENSE-2.0"),
    MIT("MIT", "https://opensource.org/license/mit"),
}

/**
 * How much speaks for a model having heard its own language, when a call may be in several. Each model's points are added up
 * for every stretch of speech, and the most points win. The weights are measured, not chosen: see docs/LANGUAGES.md.
 */
class Evidence(
    /** The letters its languages are written with. */
    val script: List<CharRange>,
    /** For the mean log-probability of what it wrote (0 is certain), where the model tells. */
    val sure: Double = 0.0,
    /** For the share of its letters that are in another script. */
    val foreign: Double = 0.0,
    /** For the letters it wrote per second. */
    val rate: Double = 0.0,
    /** For the share of its words that are among the [commonWords]. */
    val common: Double = 0.0,
    val commonWords: Set<String> = emptySet(),
    val bias: Double = 0.0,
)

private class Repository(private val base: String) {
    fun file(name: String, bytes: Long, sha256: String) = ModelFile(name, base + name, bytes, sha256)
}

/** Always a [revision], never a branch: what was measured is what everybody gets. */
private fun huggingFace(repository: String, revision: String, folder: String = "") =
    Repository("https://huggingface.co/$repository/resolve/$revision/$folder")
