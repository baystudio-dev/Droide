package com.baystudio.droide.core

import java.util.concurrent.ConcurrentHashMap

/** What the built-in scanner needs to know about one language: its words, its comments and the marks that really open text. */
internal class SyntaxRules(
    words: String,
    val comments: List<String> = listOf("//"),
    val blocks: List<Pair<String, String>> = listOf("/*" to "*/"),
    /** Characters that open text. A quote that is only a character literal belongs in [chars] instead. */
    val quotes: String = "\"'",
    val chars: String = "",
    /** Quotes whose text may continue on the next line. */
    val spanning: String = "",
    /** Quotes in which a backslash is an ordinary character. */
    val literal: String = "",
    val escape: Char = '\\',
    val triples: List<String> = emptyList(),
    /** Names that act as keywords only in front of another name, such as `data` in `data class`. */
    soft: String = "",
    /** Keywords only as the first word of a line. */
    leading: String = "",
    /** Words that follow [directive], such as `include` in `#include`. */
    directives: String = "",
    val directive: Char = '#',
    /** Primitive names that are types only after `:`, `|`, `&`, `<` or `as`. */
    types: String = "",
    val ignoreCase: Boolean = false,
    val capitalTypes: Boolean = true,
    /** Whether a name such as `MAX_SIZE` stands for a fixed value. */
    val constants: Boolean = capitalTypes,
    /** A heredoc opener. Group 1 is not empty when the end may be indented and group 2 names the end. */
    val heredoc: Regex? = null,
    /** Lines that start a documentation block, and the start of the line that ends it. */
    val documentation: Pair<String, String>? = null,
    val regex: Boolean = false,
    val jsx: Boolean = false,
    /** Characters besides letters, digits, `_` and `$` inside a name. */
    val nameChars: String = "",
) {
    val words: Set<String> = split(words)
    val soft: Set<String> = split(soft)
    val leading: Set<String> = split(leading)
    val directives: Set<String> = split(directives)
    val types: Set<String> = split(types)
    /** First characters of every mark above, so that ordinary characters cost one lookup. */
    private val marks = BooleanArray(128).also { marks ->
        (comments + blocks.map { it.first } + triples).forEach { marks[it[0].code] = true }
    }
    fun marks(c: Char): Boolean = c.code < 128 && marks[c.code]

    companion object {
        private val cache = ConcurrentHashMap<String, SyntaxRules>()
        fun of(languageId: String): SyntaxRules = cache.getOrPut(languageId) { create(languageId) }

        private val CONTROL = split("as assert await begin break case catch continue co_await co_return co_yield default defer delete do done elif else elseif elsif end ensure esac " +
            "except export fallthrough fi finally for foreach from goto guard if import in include include_once loop match new next of pass raise redo repeat require " +
            "require_once require_relative rescue rethrow retry return select switch then throw try unless until using when while with yield")
        private val LANGUAGE = split("abstract and async extends false final implements inf instanceof internal is mut nan nil no none not null nullptr open or orelse override private " +
            "protected public readonly sealed sizeof static true typeof undefined virtual xor yes \$false \$null \$true")
        private val OWN_NAMES = split("cls self super this \$this")
        private val PRIMITIVES = split("bool boolean byte char complex128 complex64 decimal double f32 f64 float float32 float64 i128 i16 i32 i64 i8 int int16 int32 int64 int8 isize long " +
            "object rune sbyte short string str u128 u16 u32 u64 u8 uint uint16 uint32 uint64 uint8 uintptr ulong ushort usize void")
        /** VS Code keeps these words the color of a declaration. */
        private val PLAIN_PRIMITIVES = setOf("c", "cpp", "csharp", "objectivec", "javascript", "typescript", "react")

        /** Splits the words of a language the way VS Code colors them. SQL and Docker keep one color for their commands. */
        fun keywordKind(word: String, languageId: String = ""): DroideHighlightKind {
            val key = word.lowercase()
            return when {
                key in OWN_NAMES -> DroideHighlightKind.CONSTANT
                key in LANGUAGE -> DroideHighlightKind.LANGUAGE
                languageId == "sql" || languageId == "dockerfile" -> DroideHighlightKind.KEYWORD
                key in CONTROL || key.length > 4 && key.startsWith("end") -> DroideHighlightKind.CONTROL
                word in PRIMITIVES && languageId !in PLAIN_PRIMITIVES -> DroideHighlightKind.TYPE
                else -> DroideHighlightKind.KEYWORD
            }
        }

        private fun split(words: String) = words.split(' ').filterTo(HashSet()) { it.isNotEmpty() }

        private val HASH = listOf("#")
        private val NONE = emptyList<Pair<String, String>>()
        private const val SHELL_HEREDOC = """(?<!<)<<(-?)[ \t]*\\?["']?([A-Za-z_][\w.-]*)["']?"""
        private const val PREPROCESSOR = "define elif elifdef elifndef else endif error if ifdef ifndef import include include_next line pragma undef warning"
        private const val C_WORDS = "auto bool break case char const continue default do double else enum extern false float for goto if inline int long nullptr " +
            "register restrict return short signed sizeof static struct switch true typedef union unsigned void volatile while " +
            "_Alignas _Alignof _Atomic _Bool _Complex _Generic _Noreturn _Static_assert _Thread_local alignas alignof static_assert thread_local typeof"
        private const val CPP_WORDS = "and asm bitand bitor catch char16_t char32_t char8_t class co_await co_return co_yield compl concept const_cast consteval constexpr " +
            "constinit decltype delete dynamic_cast explicit export friend mutable namespace new noexcept not operator or private protected public " +
            "reinterpret_cast requires static_cast template this throw try typeid typename using virtual wchar_t xor"
        private const val JS_WORDS = "async await break case catch class const continue debugger default delete do else export extends false finally for function if " +
            "import in instanceof let new null return super switch this throw true try typeof undefined var void while with yield"
        private const val JS_SOFT = "as from get of set static"

        private fun create(id: String): SyntaxRules = when (id) {
            "python" -> SyntaxRules("and as assert async await break class cls continue def del elif else except False finally for from global if import in is " +
                "lambda None nonlocal not or pass raise return self True try while with yield", HASH, NONE,
                triples = listOf("\"\"\"", "'''"), soft = "match case type", capitalTypes = false, constants = true)
            "javascript" -> SyntaxRules(JS_WORDS, quotes = "\"'`", spanning = "`", soft = JS_SOFT, regex = true, jsx = true)
            "typescript", "react", "vue", "svelte" -> SyntaxRules("$JS_WORDS enum implements interface private protected public readonly", quotes = "\"'`", spanning = "`",
                soft = "$JS_SOFT abstract asserts declare infer is keyof module namespace out override satisfies type unique",
                types = "any bigint boolean never number object string symbol unknown", regex = true, jsx = id == "react")
            "go" -> SyntaxRules("any bool break byte case chan complex128 complex64 const continue default defer else error fallthrough false float32 float64 for func go goto " +
                "if import int int16 int32 int64 int8 interface iota map nil package range return rune select string struct switch true type uint uint16 uint32 uint64 " +
                "uint8 uintptr var", quotes = "\"`", chars = "'", spanning = "`", literal = "`")
            "rust" -> SyntaxRules("as async await bool break char const continue crate dyn else enum extern f32 f64 false fn for i128 i16 i32 i64 i8 if impl in isize let loop " +
                "macro_rules match mod move mut pub ref return self Self static str struct super trait true type u128 u16 u32 u64 u8 unsafe use usize where while",
                quotes = "\"", chars = "'", spanning = "\"")
            "java" -> SyntaxRules("abstract assert boolean break byte case catch char class const continue default do double else enum extends false final finally float for " +
                "goto if implements import instanceof int interface long native new null package private protected public return short static strictfp super switch " +
                "synchronized this throw throws transient true try void volatile while", quotes = "\"", chars = "'", triples = listOf("\"\"\""),
                soft = "exports module opens permits provides record requires sealed uses var yield")
            "kotlin" -> SyntaxRules("abstract as break catch class companion const constructor continue crossinline do else false finally for fun if import in infix init inline " +
                "interface internal is lateinit noinline null object override package private protected public reified return sealed super suspend tailrec this throw " +
                "true try typealias val var vararg when while", quotes = "\"", chars = "'", triples = listOf("\"\"\""),
                soft = "actual annotation by data enum expect external final inner open operator out value where")
            "c" -> SyntaxRules("$C_WORDS class namespace private protected public template typename using virtual constexpr", directives = PREPROCESSOR, soft = "delete friend new operator")
            "cpp" -> SyntaxRules("$C_WORDS $CPP_WORDS", directives = PREPROCESSOR, soft = "final import module override")
            "objectivec" -> SyntaxRules("$C_WORDS BOOL Class FALSE IMP NO NULL SEL TRUE YES id in instancetype nil self super", directives = PREPROCESSOR,
                soft = "class namespace new private protected public template typename using virtual")
            "csharp" -> SyntaxRules("abstract as async await base bool break byte case catch char checked class const continue decimal default delegate do double else enum event " +
                "explicit extern false finally fixed float for foreach get goto if implicit in int interface internal is lock long nameof namespace new null object operator " +
                "out override params private protected public readonly ref return sbyte sealed set short sizeof stackalloc static string struct switch this throw true try " +
                "typeof uint ulong unchecked unsafe ushort using var virtual void volatile while yield", quotes = "\"", chars = "'", triples = listOf("\"\"\""),
                directives = "define elif else endif endregion error if line nullable pragma region undef warning",
                soft = "alias ascending by descending dynamic equals from global group init into join let on orderby partial record required scoped select when where with")
            "php" -> SyntaxRules("\$this abstract and array as bool break callable case catch class clone const continue declare default do echo else elseif empty enddeclare " +
                "endfor endforeach endif endswitch endwhile enum exit extends false FALSE final finally float fn for foreach function global goto if implements include " +
                "include_once instanceof insteadof int interface isset iterable list match mixed namespace never new null NULL or parent print private protected public readonly " +
                "require require_once return self static string switch throw trait true TRUE try unset use var void while xor yield",
                comments = listOf("//", "#"), spanning = "\"'", heredoc = Regex("""(<<<)[ \t]*["']?([A-Za-z_]\w*)["']?[ \t]*$"""))
            "ruby" -> SyntaxRules("BEGIN END alias and attr_accessor attr_reader attr_writer begin break case class def defined? do else elsif end ensure extend false for if in " +
                "include module next nil not or prepend private protected public raise redo require require_relative rescue retry return self super then true undef " +
                "unless until when while yield", HASH, NONE, quotes = "\"'`", spanning = "\"'`", regex = true,
                heredoc = Regex("""(?<![\w<])<<([~-]?)["']?([A-Z_][A-Z0-9_]+|(?<=[~-])\w+|(?<=[~-]["'])\w+)["']?"""), documentation = "=begin" to "=end")
            "swift" -> SyntaxRules("actor any Any as associatedtype async await break case catch class continue default defer deinit do dynamic else enum extension fallthrough false " +
                "fileprivate final for func guard if import in init inout internal is let nil open override private protocol public repeat rethrows return self Self some " +
                "static struct subscript super switch throw throws true try typealias unowned var weak where while", quotes = "\"", triples = listOf("\"\"\""),
                directives = "available else elseif endif if selector", soft = "convenience get indirect lazy mutating nonisolated nonmutating operator optional prefix postfix required set")
            "dart" -> SyntaxRules("abstract as assert async await bool break case catch class const continue covariant default do double dynamic else enum export extends extension " +
                "external factory false final finally for if implements import in int interface is late library mixin new null num on part required rethrow return " +
                "sealed static super switch this throw true try typedef var void while with yield", triples = listOf("\"\"\"", "'''"),
                soft = "base get hide of operator set show when")
            "scala" -> SyntaxRules("abstract case catch class def do else enum extends false final finally for forSome given if implicit import lazy match new null object override " +
                "package private protected return sealed super then this throw trait true try type val var while with yield", quotes = "\"", chars = "'",
                triples = listOf("\"\"\""), soft = "end extension inline opaque open transparent using")
            "zig" -> SyntaxRules("align allowzero and anyerror anyframe anytype asm async await bool break callconv catch comptime const continue defer else enum errdefer error export " +
                "extern f32 f64 false fn for i16 i32 i64 i8 if inline isize linksection noalias noreturn null opaque or orelse packed pub resume return struct suspend switch " +
                "test threadlocal true try type u16 u32 u64 u8 undefined union unreachable usingnamespace usize var void volatile while", blocks = NONE, quotes = "\"", chars = "'")
            "solidity" -> SyntaxRules("abstract address anonymous as assembly assert bool break bytes bytes32 bytes4 calldata case catch constant constructor continue contract default " +
                "delete do else emit enum error event external fallback false fixed for function if immutable import indexed int int256 interface internal is leave let library " +
                "mapping memory modifier new override payable pragma private public pure receive require return returns revert storage string struct super switch this throw true " +
                "try type uint uint128 uint16 uint256 uint32 uint64 uint8 unchecked using view virtual while", soft = "from global")
            "proto" -> SyntaxRules("bool bytes double edition enum extend extensions false fixed32 fixed64 float group import int32 int64 map message oneof option optional package " +
                "public repeated required reserved returns rpc service sfixed32 sfixed64 sint32 sint64 stream string syntax to true uint32 uint64 weak", capitalTypes = false)
            "prisma" -> SyntaxRules("false null true", leading = "datasource enum generator model type view")
            "terraform" -> SyntaxRules("any bool else endfor endif false for if in list map null number object set string true tuple", listOf("#", "//"), quotes = "\"",
                leading = "backend check connection data dynamic import lifecycle locals module moved output provider provisioner removed required_providers resource terraform variable",
                heredoc = Regex("""<<(-?)([A-Za-z_]\w*)[ \t]*$"""), capitalTypes = false, nameChars = "-")
            "graphql" -> SyntaxRules("directive enum extend false fragment implements input interface mutation null on query repeatable scalar schema subscription true type union",
                HASH, NONE, quotes = "\"", triples = listOf("\"\"\""))
            "shell" -> SyntaxRules("alias break case continue declare do done elif else esac eval exec exit export false fi for function if in local read readonly return select set " +
                "shift source test then time trap true typeset unset until while", HASH, NONE, spanning = "\"'", literal = "'", capitalTypes = false, heredoc = Regex(SHELL_HEREDOC))
            "dockerfile" -> SyntaxRules("AS", HASH, NONE, leading = "add arg cmd copy entrypoint env expose from healthcheck label maintainer onbuild run shell stopsignal user volume workdir",
                heredoc = Regex(SHELL_HEREDOC), capitalTypes = false)
            "makefile" -> SyntaxRules("", HASH, NONE, leading = "define else endef endif export ifdef ifeq ifndef ifneq include override private sinclude undefine unexport vpath",
                capitalTypes = false)
            "r" -> SyntaxRules("break else FALSE for function if in Inf library NA NaN next NULL repeat require return source TRUE while", HASH, NONE, spanning = "\"'",
                capitalTypes = false, nameChars = ".")
            "perl" -> SyntaxRules("and cmp continue default defined die do else elsif eq eval for foreach ge given goto gt if last le local lt my ne next no not or our package redo " +
                "require return state sub undef unless until use when while xor", HASH, NONE, quotes = "\"'`", spanning = "\"'`", capitalTypes = false, regex = true,
                heredoc = Regex("""(?<![\w<)\]\}])<<(~?)["']?((?<=["'])[\w ]+|[A-Z_]\w*)["']?"""), documentation = "=" to "=cut")
            "powershell" -> SyntaxRules("\$false \$null \$true begin break catch class continue data do dynamicparam else elseif end enum exit filter finally for foreach function hidden if in param " +
                "process return static switch throw trap try until using while", HASH, listOf("<#" to "#>"), spanning = "\"'", literal = "'", escape = '`',
                ignoreCase = true, heredoc = Regex("""@()(["'])[ \t]*$"""), capitalTypes = false, nameChars = "-")
            "elixir" -> SyntaxRules("after alias and case catch cond def defdelegate defexception defguard defguardp defimpl defmacro defmacrop defmodule defoverridable defp " +
                "defprotocol defstruct do else end false fn for if import in nil not or quote raise receive require reraise rescue super true try unless unquote use when with",
                HASH, NONE, quotes = "\"'", spanning = "\"", triples = listOf("\"\"\"", "'''"))
            "erlang" -> SyntaxRules("after and andalso band begin bnot bor bsl bsr bxor case catch cond div else end false fun if let maybe not of or orelse receive rem true try undefined when xor",
                listOf("%"), NONE, spanning = "\"'", directive = '-', directives = "behavior behaviour callback compile define else endif export export_type ifdef " +
                    "ifndef import include include_lib module opaque record spec type undef vsn")
            "haskell" -> SyntaxRules("case class data default deriving do else foreign if import in infix infixl infixr instance let module newtype of then type where",
                listOf("--"), listOf("{-" to "-}"), quotes = "\"", chars = "'", soft = "as family forall hiding qualified", nameChars = "'")
            "clojure" -> SyntaxRules("and case catch comment cond condp declare def definterface defmacro defmethod defmulti defn defn- defonce defprotocol defrecord defstruct " +
                "deftype do doseq dotimes false finally fn for if if-let if-not import let letfn loop new nil not ns or quote recur require throw true try use var " +
                "when when-first when-let when-not while", listOf(";"), NONE, quotes = "\"", spanning = "\"", capitalTypes = false, nameChars = "-?!*+<>=/.")
            "nim" -> SyntaxRules("addr and as asm bind block bool break case cast char concept const continue converter defer discard distinct div do elif else end enum except export " +
                "false finally float float32 float64 for from func if import in include int int16 int32 int64 int8 interface is isnot iterator let macro method mixin mod nil not " +
                "notin object of or out proc ptr raise ref return shl shr static string template true try tuple type uint uint16 uint32 uint64 uint8 using var void when while " +
                "xor yield", HASH, listOf("##[" to "]##", "#[" to "]#"), quotes = "\"", chars = "'", triples = listOf("\"\"\""))
            "toml" -> SyntaxRules("false inf nan true", HASH, NONE, literal = "'", triples = listOf("\"\"\"", "'''"), capitalTypes = false, nameChars = "-")
            "cmake" -> "break continue else elseif endforeach endfunction endif endmacro endwhile foreach function if macro return while".let { control ->
                SyntaxRules("$control ${control.uppercase()} AND COMMAND DEFINED EQUAL EXISTS FALSE GREATER INTERFACE LESS MATCHES NOT OFF ON OR PRIVATE PUBLIC REQUIRED STREQUAL " +
                    "TARGET TRUE VERSION_EQUAL VERSION_GREATER VERSION_GREATER_EQUAL VERSION_LESS VERSION_LESS_EQUAL", HASH, NONE, quotes = "\"", spanning = "\"", capitalTypes = false)
            }
            "vim" -> SyntaxRules("abort augroup au autocmd break call catch cmap cnoremap command const continue def dict echo echoerr echohl echom echomsg else elseif enddef endfor endfunc " +
                "endfunction endif endtry endwhile exec execute export final finally finish for func function hi highlight if imap import in inoremap let lua map nmap nnoremap " +
                "noremap normal nunmap omap onoremap python3 range return runtime set setglobal setlocal silent source syn syntax throw tmap tnoremap try unlet unmap var vim9script " +
                "vmap vnoremap while xmap xnoremap", emptyList(), NONE, literal = "'", capitalTypes = false)
            "latex" -> SyntaxRules("", listOf("%"), NONE, quotes = "", capitalTypes = false)
            "assembly" -> SyntaxRules("", listOf("//", ";", "# ", "@ "), quotes = "\"", chars = "'", directives = PREPROCESSOR, capitalTypes = false)
            "properties", "ini" -> SyntaxRules("false true", HASH, NONE, capitalTypes = false)
            "sql" -> SyntaxRules("add all alter and any array as asc authorization begin between bigint binary boolean by cascade case cast char character check collate column commit " +
                "constraint create cross current_date current_time current_timestamp cursor database date decimal declare default delete desc distinct do double drop else end escape " +
                "except exec execute exists explain false fetch float for foreign from full function grant group having if ilike in index inner insert int integer intersect interval " +
                "into is join key language left like limit loop merge natural no not null numeric of offset on or order out outer over partition precision primary procedure real " +
                "references rename replace restrict return returning returns revoke right rollback row rows schema select sequence set smallint table temporary text then time timestamp to " +
                "transaction trigger true truncate union unique update use using values varchar view when where while with", listOf("--", "# "), quotes = "\"'`", spanning = "'", literal = "'\"`",
                ignoreCase = true, capitalTypes = false)
            "lua", "luau" -> LUA_WORDS.let { SyntaxRules(if (id == "lua") "$it goto" else it, listOf("--"), NONE, quotes = if (id == "lua") "\"'" else "\"'`", capitalTypes = false) }
            else -> SyntaxRules(COMMON_WORDS)
        }

        // Lua leaves words such as `new`, `data` and `type` free for names.
        private const val LUA_WORDS = "and break do else elseif end false for function if in local nil not or repeat return self then true until while"
        /** For contributed languages that bring neither a grammar nor rules of their own. */
        private const val COMMON_WORDS = "abstract async await break case catch class const continue def default do else enum export extends false final finally fn for from fun func " +
            "function if implements import in interface let match module namespace new nil none null operator override package private protected public return self static struct super " +
            "switch this throw trait true try type typeof using val var void when where while with yield"
    }
}
