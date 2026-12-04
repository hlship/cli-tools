(ns ^:no-doc net.lewisship.cli-tools.markdown
  "Minimal support for Markdown formatting inside docstrings used as tool, group, and
  command documentation (and in option and positional argument descriptions).

  Supported:

  - `**bold**` or `__bold__`
  - `*italic*` or `_italic_`
  - `` `inline code` ``
  - fenced code blocks, delimited by lines starting with three backticks (```` ``` ````)

  This is intentionally not a full Markdown implementation; it exists to let documentation
  authors use familiar, lightweight markup and have it render reasonably with ANSI
  formatting (or be ignored entirely, if ANSI output is disabled)."
  (:require [clojure.string :as string]
            [net.lewisship.cli-tools.styles :refer [style]]))

;; Order matters: longer/more specific markers must be attempted before shorter ones
;; that are a prefix of them (e.g., "**" before "*").
;;
;; The underscore-delimited italic form requires non-word-character boundaries on
;; either side, so that identifiers such as `snake_case_name` are not misinterpreted
;; as emphasis.
(def ^:private inline-pattern
  #"`[^`]+`|\*\*[^*]+\*\*|__[^_]+__|\*[^*\s][^*]*\*|(?<!\w)_[^_\s](?:[^_]*[^_\s])?_(?!\w)")

(defn- strip-markers
  "Removes `n` characters from both the start and end of `token`."
  [^String token n]
  (subs token n (- (count token) n)))

(defn- token->span
  [^String token]
  (cond
    (string/starts-with? token "`")
    [(style :markdown-code) (strip-markers token 1)]

    (string/starts-with? token "**")
    [(style :markdown-bold) (strip-markers token 2)]

    (string/starts-with? token "__")
    [(style :markdown-bold) (strip-markers token 2)]

    (string/starts-with? token "*")
    [(style :markdown-italic) (strip-markers token 1)]

    :else
    [(style :markdown-italic) (strip-markers token 1)]))

(defn parse-inline
  "Parses a single line of text (with no embedded newlines) for simple Markdown
  emphasis and inline code, as described in the namespace docstring.

  Returns a seq (specifically not a vector, so that it is treated by `compose`/`wrap`
  as a group of inputs, not as a span declaration) of strings and compose-ready
  span vectors; this can be passed directly to `clj-commons.ansi/compose`, `pout`,
  `perr`, or `wrap`."
  [text]
  (if (or (string/blank? text)
          (not (re-find inline-pattern text)))
    (list text)
    (let [m (re-matcher inline-pattern text)]
      (loop [last-end 0
             result   []]
        (if (.find m)
          (let [start  (.start m)
                end    (.end m)
                before (when (> start last-end) (subs text last-end start))
                span   (token->span (.group m))]
            (recur end (cond-> result
                        before (conj before)
                        true (conj span))))
          (let [tail (when (> (count text) last-end) (subs text last-end))]
            (seq (cond-> result
                   tail (conj tail)))))))))

(defn- fence-line?
  [line]
  (string/starts-with? (string/triml line) "```"))

(defn split-blocks
  "Splits a seq of lines (already stripped of any common leading indentation) into
  a seq of blocks, to distinguish regular text from fenced (```) code blocks.

  Each block is a map of :type (:text or :code) and :lines (a seq of strings).
  The fence lines themselves are consumed and do not appear in the output."
  [lines]
  (loop [[line & more] lines
         in-code? false
         current  []
         blocks   []]
    (cond
      (nil? line)
      (cond-> blocks
        (seq current) (conj {:type (if in-code? :code :text) :lines current}))

      (fence-line? line)
      (recur more
             (not in-code?)
             []
             (cond-> blocks
               (seq current) (conj {:type (if in-code? :code :text) :lines current})))

      :else
      (recur more in-code? (conj current line) blocks))))
