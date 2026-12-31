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
                    commonWords = ENGLISH_WORDS,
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
        CallLanguage(
            "de",
            SpeechModelInfo(
                // It knows 25 languages, but only German and English were measured: see docs/SPEECH.md.
                id = "parakeet-tdt-0.6b-ultra", type = ModelType.NEMO_TRANSDUCER, folder = "parakeet-tdt-0.6b-ultra",
                name = "Parakeet Ultra", author = "Moondream, from NVIDIA's Parakeet TDT 0.6B v3, converted by sherpa-onnx",
                source = "https://huggingface.co/moondream/parakeet-ultra", licence = Licence.CC_BY_4,
                // Better at it than the English model, which is a fifth of the size and stays for those who do not need German.
                alsoHears = setOf("en"),
                files = huggingFace("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-ultra-int8", "4b0343cafa24552cee726dedd0c36d7aaf97d87d").run {
                    TransducerFiles(
                        encoder = file("encoder.int8.onnx", 653312951, "11c856ea0e80397aeff33bdb14ff80e7adf67d331da1797626a9c57b16aa1250"),
                        decoder = file("decoder.int8.onnx", 11845274, "1fab98fe6c12aded87d2da66272cc9e148d0a0044ce3850a12fe56302ec4a922"),
                        joiner = file("joiner.int8.onnx", 6355277, "8a71aaccfdba3d451775507a889afd2257d2e754463fd81095a8c8f290f924c2"),
                        tokens = file("tokens.txt", 93939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
                    )
                },
                evidence = Evidence(
                    script = listOf('a'..'z', 'A'..'Z', 'ä'..'ä', 'ö'..'ö', 'ü'..'ü', 'Ä'..'Ä', 'Ö'..'Ö', 'Ü'..'Ü', 'ß'..'ß'),
                    foreign = -2.46, rate = .14, common = 7.75, bias = -5.64, commonWords = ENGLISH_WORDS + GERMAN_WORDS,
                ),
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

    /** Those that hear [codes] together. Languages may share one, and one that hears another chosen language too makes that one's own unnecessary. */
    fun models(codes: Set<String>): List<SpeechModelInfo> = of(codes).map { it.model }.let { own -> modelsAmong(codes) { it in own } }

    /** The same for a part of the user's languages, when only the models that are [here] can be used. */
    fun modelsAmong(codes: Set<String>, here: (SpeechModelInfo) -> Boolean): List<SpeechModelInfo> =
        of(codes).map { language -> ALL.map { it.model }.firstOrNull { language.code in it.alsoHears && here(it) } ?: language.model }.distinctBy { it.id }

    /** Everything that has to be on the phone. */
    fun files(codes: Set<String>): List<ModelFile> = models(codes).flatMap { it.files.all } + VOICES

    /** Everything that may be on the phone, whatever was chosen. */
    val everyFile: List<ModelFile> get() = ALL.map { it.model }.distinctBy { it.id }.flatMap { it.files.all } + VOICES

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

/**
 * [id] is written into transcripts, so it never changes. [name] and [author] are the credit. [alsoHears]: codes of languages that have a
 * model of their own, but which this one writes at least as well. Whoever chose both needs only this one.
 */
class SpeechModelInfo(
    val id: String, val type: ModelType, folder: String, val name: String, val author: String, val source: String, val licence: Licence,
    files: TransducerFiles, val evidence: Evidence, val alsoHears: Set<String> = emptySet(),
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

private val ENGLISH_WORDS = (
    "the be to of and a in that have i it for not on with he as you do at this but his by from they we say her she or an will my " +
        "one all would there their what so up out if about who get which go me when make can like time no just him know take into " +
        "your good some could them see other than then now only come its over think also back after use two how our work first well " +
        "way even want because any these give day most us is are was were been has had did does am im dont thats youre yeah yes okay " +
        "ok oh um uh right really very here where why more got going gonna"
    ).split(' ').toSet()

/** Without those that are English words too, such as "was" and "in". */
private val GERMAN_WORDS = (
    "ich sie das ist du nicht die und es der wir zu er ein ja mir mit wie den mich auf dass aber eine haben hier war wenn für ihr " +
        "sind von dich dir noch da nein nur einen uns kann dem auch als hab schon ihn habe um doch aus mal jetzt wo sein muss einem " +
        "nach oder mehr wird bei wer alles nichts werden sehr warum immer etwas dann im wollen können einer denn vor weil machen gibt " +
        "okay zum weiß wieder diese soll dein mein würde ihnen über zeit meine heute keine danke wirklich morgen genau vielleicht des " +
        "sich hatte wurde durch unter bis kein ganz viel dieser deine damit hallo tschüss bitte müssen halt eigentlich eben natürlich " +
        "zur vom sagen gesagt gemacht waren wäre möchte machst hast bist gehen geht kommt ihre ihrer seine seiner eines beim wurden " +
        "konnte viele andere anderen jahre jahr zwischen während dieses einige könnte sondern"
    ).split(' ').toSet()
