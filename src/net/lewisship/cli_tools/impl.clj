(ns ^:no-doc net.lewisship.cli-tools.impl
  "Private namespace for implementation details for new.lewisship.cli-tools, subject to change."
  (:require [clojure.string :as string]
            [clj-commons.ansi :as ansi :refer [compose pout perr]]
            [net.lewisship.cli-tools.markdown :as markdown]
            [net.lewisship.cli-tools.styles :refer [style]]
            [net.lewisship.cli-tools.terminal :refer [*terminal-width*]]
            [net.lewisship.cli-tools.trie :as trie]
            [clojure.tools.cli :as cli]
            [clj-commons.humanize :as h]
            [clj-commons.humanize.inflect :as inflect]
            [clojure.java.io :as io])
  (:import (java.util.regex Pattern)))

(def prevent-exit false)

(def ^:dynamic *tool-options*
  "Bound by [[dispatch]] so that certain functions, such as help, can operate."
  nil)

(def ^:dynamic *command-map*
  "Bound to the command map selected by dispatch for execution."
  nil)

(def ^:dynamic *introspection-mode*
  "When true, defcommands, when invoked, bypass normal logic and simply return the
  command spec. Used when extracting options for completions."
  false)

(def ^:private supported-keywords #{:in-order :pass-through :args :options :command :title :let :validate})

(defn- format-command-name
  [value]
  (if (string? value)
    value
    (let [[prefix suffix] value]
      (list
        [(style :command-prefix) prefix]
        [(style :command-suffix) suffix]))))

(defn- formatted-command-names
  [command-root command-names]
  (loop [command-map command-root
         result []
         [command-name & more-command-names] command-names]
    (if (nil? command-name)
      (interpose " " result)
      (let [{:keys [split-command-name subs]} (get command-map command-name)]
        (recur subs
               ;; Fall back to the plain name if the command map has no split name
               (conj result (format-command-name
                              (or split-command-name command-name)))
               more-command-names)))))

(defn- compose-command-path
  [command-path]
  (let [tool-name (:tool-name *tool-options*)]
    (when tool-name
      (list
        [(style :tool-name) tool-name]
        (when (seq command-path)
          (list " "
                [(style :command-path)
                 (formatted-command-names (:command-root *tool-options*)
                                          command-path)]))))))

(defn command-path
  []
  (compose-command-path (:command-path *command-map*)))

(defn exit
  [status]
  (when-not prevent-exit
    (System/exit status))
  ;; If in testing mode ...
  (throw (ex-info "Exit" {:status status})))

;; better-cond is a better implementation, but has some dependencies
(defmacro cond-let
  "An alternative to `clojure.core/cond` where instead of a test/expression pair, it is possible
  to have a :let/binding vector pair."
  [& clauses]
  (cond (empty? clauses)
        nil

        (not (even? (count clauses)))
        (throw (ex-info (str `cond-let " requires an even number of forms")
                        {:form &form
                         :meta (meta &form)}))

        :else
        (let [[test expr-or-binding-form & more-clauses] clauses]
          (if (= :let test)
            `(let ~expr-or-binding-form (cond-let ~@more-clauses))
            ;; Standard case
            `(if ~test
               ~expr-or-binding-form
               (cond-let ~@more-clauses))))))

(defn- inject-commas
  [terms]
  (interpose ", " terms))

(defn- numberword
  [n]
  (if (< n 20)
    (h/numberword n)
    (format "%,2d" n)))

(defn compose-list
  ([terms]
   (compose-list terms nil))
  ([terms opts]
   (let [{:keys [max-terms font formatter]
          :or   {font      :bold.green
                 max-terms 3
                 formatter identity}} opts
         n (count terms)
         terms' (sort terms)
         wrap (fn [term]
                [font (formatter term)])]
     (cond
       ;; First two cases are for correctness
       (zero? n)
       nil

       (= 1 n)
       (-> terms first wrap)

       (= 2 n)
       (list
         (-> terms' first wrap)
         " or "
         (-> terms' second wrap))

       (<= n max-terms)
       (let [n' (dec n)
             leading-terms (take n' terms')
             final-term (nth terms' n')]
         (concat
           (inject-commas (map wrap leading-terms))
           [", or " (wrap final-term)]))

       :else
       (let [listed-terms (take max-terms terms')
             n-unlisted (- n max-terms)]
         (concat
           (inject-commas (map wrap listed-terms))
           [(str " (or "
                 (numberword n-unlisted) " "
                 (inflect/pluralize-noun n-unlisted "other") ")")]))))))

(defn- arg-spec->str
  [arg-spec]
  (let [{:keys [label optional repeatable]} arg-spec]
    (apply str
           (when optional "[")
           label
           (when optional "]")
           (when repeatable
             (if optional "*" "+")))))

(defn first-sentence
  "Returns the first sentence of the first paragraph, joining wrapped lines."
  [s]
  (when (string? s)
    (let [paragraph (->> s
                         string/trim
                         string/split-lines
                         (take-while (complement string/blank?))
                         (map string/trim)
                         (string/join " "))
          sentence (first (string/split paragraph #"\s*\.(?:\s+|$)"))]
      (when-not (string/blank? sentence)
        sentence))))

(defn- indentation-of-line
  [line]
  (if (string/blank? line)
    [0 ""]
    (let [[_ indent text] (re-matches #"(\s+)(.*)" line)]
      (if
        (some? indent)
        [(count indent) text]
        [0 line]))))

(defn- strip-indent
  [strip-chars [indent text]]
  (if (<= indent strip-chars)
    text
    (str (apply str (repeat (- indent strip-chars) " "))
         text)))

(defn- extend-result
  [result line current]
  (conj (cond-> result current (conj current)) line))

(defn- combine-lines
  "Combines consecutive non-indented lines into a single line, so that
  the lines can be word-wrapped."
  [lines]
  (loop [result []
         current nil
         [line & more-lines] lines]
    (cond
      (nil? line)
      (cond-> result current (conj current))

      (= "" line)
      (recur (extend-result result line current)
             nil
             more-lines)


      ;; Indented lines are complete an assembled line then are added.
      (string/starts-with? line " ")
      (recur (extend-result result line current)
             nil
             more-lines)

      current
      (recur result
             (str current " " line)
             more-lines)

      :else
      (recur result line more-lines))))


(defn- render-block-lines
  "Converts a single block (as produced by markdown/split-blocks) into a seq of
  compose-ready lines.  Code blocks are rendered verbatim, line-by-line, in the
  :markdown-code style, without being merged with neighboring lines or scanned
  for inline Markdown.  Text blocks are merged (via combine-lines) into long lines
  ready for word-wrapping, and are scanned for inline Markdown (bold, italic,
  inline code)."
  [{:keys [type lines]}]
  (if (= type :code)
    (map (fn [line] [(style :markdown-code) line]) lines)
    (->> lines
         combine-lines
         (map markdown/parse-inline))))

(defn- rebuild-docstring
  "Breaks a docstring into individual lines, strips out common indent, then rebuilds
  consecutive lines into long lines ready for word-wrapping.  Fenced (```) code blocks
  are identified and preserved verbatim; remaining text is scanned for basic Markdown
  formatting (bold, italic, inline code)."
  [docstring]
  (let [docstring' (string/trim docstring)
        indent+lines (->> docstring'
                          string/split-lines
                          (map indentation-of-line))
        non-zero-indents (->> indent+lines
                              (map first)
                              (remove zero?))
        lines' (if (empty? non-zero-indents)
                 (map second indent+lines)                  ; just the individual lines
                 (let [indentation (reduce min non-zero-indents)]
                   (map #(strip-indent indentation %) indent+lines)))]
    (->> lines'
         markdown/split-blocks
         (mapcat render-block-lines)
         ;; Add hard breaks after each long line
         (interpose "\n"))))

(defn- wrap-and-indent
  "Splits the line, indenting subsequent lines by the indentation amount.
  If the terminal width less the indent is below 1, just returns the lines 
  separated by newlines.

  Any line that is a plain string is first scanned for inline Markdown formatting
  (bold, italic, inline code); lines that are already composed (e.g., the result
  of [[rebuild-docstring]]) are passed through unchanged."
  [indent & lines]
  (let [width (- *terminal-width* indent)
        width' (if (pos? width)
                 width
                 *terminal-width*)
        indent-block (apply str "\n" (repeat indent " "))
        lines' (map #(if (string? %) (markdown/parse-inline %) %) lines)]
    (->> (apply ansi/wrap width' lines')
         (interpose indent-block))))

(defn- print-summary
  [command-doc command-map]
  (let [{:keys [command-path]} *command-map*
        {:keys [command-name positional-specs summary]} command-map
        arg-strs (map arg-spec->str positional-specs)]
    (pout
      "Usage: "
      ;; A stand-alone tool doesn't have a tool-name or command-path; it just
      ;; uses its command-name. A command within a multi-command tool has a command-path
      ;; (which already includes the command name).
      (if command-path
        (compose-command-path command-path)
        [(style :command-path) command-name])
      " [OPTIONS]"
      (map list (repeat " ") arg-strs))
    (when command-doc
      (->> command-doc rebuild-docstring (wrap-and-indent 0) pout))

    ;; There's always at least -h/--help:
    (pout "\nOptions:\n" summary)

    (when (seq positional-specs)
      (let [max-label-width (->> positional-specs
                                 (map :label)
                                 (map count)
                                 (reduce max)
                                 ;; For indentation
                                 (+ 2))
            lines (for [{:keys [label doc]} positional-specs]
                    (list
                      [{:width max-label-width}
                       [(style :option-label) label]]
                      ": "
                      (wrap-and-indent (+ max-label-width 2) doc)))]
        (pout "\nArguments:")
        (pout (interpose \newline lines))))))

(defn print-errors
  [errors]
  (let [{:keys [tool-name]} *tool-options*]
    (perr
      [(style :parse-error)
       (inflect/pluralize-noun (count errors) "Error")
       (when tool-name
         (list
           " in "
           (command-path)))
       ":"
       (if (= 1 (count errors))
         (list " " (first errors))
         (map list (repeat "\n  ") errors))])))

(defn- format-option-summary
  [max-option-width max-default-width summary-part]
  (let [{:keys [opt-label default opt-desc]} summary-part
        indent (cond-> (+ max-option-width max-default-width 3)
                       (pos? max-default-width) inc)]
    (list
      "  "
      [{:width max-option-width
        :align :left} opt-label]
      " "
      [{:width max-default-width
        :align :left} default]
      (when (pos? max-default-width)
        " ")
      (wrap-and-indent indent
                       opt-desc))))

(defn- make-summary-part
  "Given a single compiled option spec, into a compose-compatible label, a width for that label,
  a compose-compatible default description, and a width for the description."
  [show-defaults? spec]
  (let [{:keys [short-opt long-opt required desc
                default default-desc default-fn]} spec
        opt (cond (and short-opt long-opt) (str short-opt ", " long-opt)
                  long-opt (str "    " long-opt)
                  short-opt short-opt)
        opt-label (if required
                    (str opt " " required)
                    opt)
        default-desc (if show-defaults?
                       (or default-desc
                           (when (contains? spec :default)
                             (if (some? default)
                               (str default)
                               "nil"))
                           (when default-fn "<computed>")
                           "")
                       "")]
    {:opt-label     [(style :option-label) opt-label]
     :opt-width     (.length opt-label)
     :default       [(style :option-default) default-desc]
     :default-width (.length default-desc)
     :opt-desc      desc}))

(defn summarize-specs
  [specs]
  (if (seq specs)
    (let [show-defaults? (some #(or (contains? % :default)
                                    (contains? % :default-fn)) specs)
          parts (map #(make-summary-part show-defaults? %) specs)
          max-of (fn [k] (->> parts
                              (map k)
                              (reduce max)))
          max-opt-width (max-of :opt-width)                 ; Indent by two
          max-default-width (max-of :default-width)
          lines (interpose \newline
                           (map #(format-option-summary max-opt-width max-default-width %) parts))]
      (compose lines))
    ""))

(defn- compile-positional-spec
  "Positional specs are similar to option specs."
  [command-name terms]
  (let [[label & more] terms]
    ;; The label is required, then it's the optional documentation string
    (if (-> more first string?)
      (recur command-name
             (into [label :doc (first more)]
                   (rest more)))
      (let [spec-map (apply hash-map more)
            {:keys [id]} spec-map
            invalid-keys (-> spec-map
                             ;; :id is actually set from the local symbol
                             (dissoc :id :doc :optional :repeatable :parse-fn :update-fn :assoc-fn :validate)
                             keys
                             sort)
            {:keys [validate update-fn repeatable doc optional parse-fn assoc-fn]} spec-map
            _ (when (and update-fn assoc-fn)
                (throw (ex-info "May only specify one of :update-fn and :assoc-fn"
                                {:command-name command-name
                                 :spec         spec-map})))
            assoc-fn' (cond
                        assoc-fn
                        assoc-fn

                        update-fn
                        (fn [m k v]
                          (update m k update-fn v))

                        repeatable
                        (fn [m k v]
                          (update m k (fnil conj []) v))

                        :else
                        assoc)]
        (when (seq invalid-keys)
          (perr (format "Warning: command %s, argument %s contains invalid key(s): %s"
                        command-name
                        id
                        (string/join ", " invalid-keys))))
        {:label      label
         :id         id
         :doc        doc
         :optional   optional
         :repeatable repeatable
         :assoc-fn   assoc-fn'
         :parse-fn   (or parse-fn identity)
         :validate   validate}))))

(defn- compile-positional-specs
  [command-name specs]
  (let [compiled (map #(compile-positional-spec command-name %) specs)]
    (loop [[this-spec & more-specs] compiled
           ids #{}
           optional-id nil
           repeatable-id nil]
      ;; Do some validation before returning the seq of positional specs (each a map)
      (cond-let
        (nil? this-spec)
        compiled

        :let [this-id (:id this-spec)]

        (contains? ids this-id)
        (throw (ex-info (str "Argument " this-id " of command " command-name " is not unique")
                        {:command-name command-name
                         :spec         this-spec}))

        ;; Use the keyword ids, not the labels, since these are programmer errors, not a runtime error

        (and optional-id
             (not (:optional this-spec)))
        (throw (ex-info (str "Argument " this-id " of command " command-name " is not optional but follows optional argument " optional-id)
                        {:command-name command-name
                         :spec         this-spec}))

        (some? repeatable-id)
        (throw (ex-info (str "Argument " this-id " of command " command-name " follows repeatable argument " repeatable-id ", but only the final argument may be repeatable")
                        {:command-name command-name
                         :spec         this-spec}))

        :else
        (recur more-specs
               (conj ids this-id)
               (or (when (:optional this-spec)
                     this-id)
                   optional-id)
               (or (when (:repeatable this-spec)
                     this-id)
                   repeatable-id))))))

(defn- validate-argument
  "Validates the value against the :validate vector of the spec, returning nil on
   success, or the first error.  A validation fn that returns false or throws an exception
   is a failure."
  [positional-spec value]
  (loop [[validation-fn validation-msg & more] (:validate positional-spec)]
    (when validation-fn
      (if-not (try
                (validation-fn value)
                (catch Exception _ false))
        validation-msg
        (recur more)))))

(defn- parse-positional-arguments
  "Parses the remaining command line arguments based on the positional specs.
  Returns [map errors] where map is keyed on argument id, and errors is a seq of strings."
  [positional-specs arguments]
  (loop [state {:specs           positional-specs
                :remaining       arguments
                :argument-map    {}
                :errors          []
                :ignore-required false}]
    (cond-let
      :let [{:keys [specs remaining argument-map errors ignore-required]} state
            [this-spec & more-specs] specs
            {:keys [label repeatable optional parse-fn assoc-fn id]} this-spec
            [this-argument & more-arguments] remaining]

      ;; specs and arguments exhausted
      (and (nil? this-spec)
           (nil? this-argument))
      [argument-map errors]

      ;; Hit the first optional argument and out of command line arguments.
      ;; Since all subsequent arguments must be optional (verified by compile), we can stop here.
      (and (nil? this-argument)
           ;; After the first argument is consumed by a repeatable, we treat the repeatable
           ;; command as optional.
           (or optional ignore-required))
      [argument-map errors]

      ;; Have a required argument and nothing to match it against.
      (nil? this-argument)
      [argument-map (conj errors (str "No value for required argument " label))]

      ;; Ran out of specs before running out of arguments.
      (nil? this-spec)
      [argument-map (conj errors (format "Unexpected argument '%s'" this-argument))]

      :let [[parsed error] (try
                             [(parse-fn this-argument) nil]
                             (catch Exception t
                               [nil (format "Error in %s: %s" label (ex-message t))]))]

      error
      [argument-map (conj errors (str label ": " error))]

      :let [validation-error (validate-argument this-spec parsed)]

      (some? validation-error)
      [argument-map (conj errors (str label ": " validation-error))]

      :else
      (let [state' (assoc state
                     ;; Consume an argument
                     :remaining more-arguments
                     ;; Apply the argument
                     :argument-map (assoc-fn argument-map id parsed))]
        (recur (if repeatable
                 ;; leave the last, repeatable spec in place
                 (assoc state' :ignore-required true)
                 ;; Not repeatable; it has "consumed" an argument, so continue with
                 ;; next spec and next argument
                 (assoc state' :specs more-specs)))))))

(defn abort
  [& compose-inputs]
  (apply perr compose-inputs)
  (exit 1))

(defn- fail
  [message state form]
  (throw (ex-info message
                  {:state state
                   :form  form})))

(defmulti consumer (fn [state _form]
                     ; Dispatch on the type of value to be consumed
                     (:consuming state))
  :default ::default)

(defmethod consumer ::default
  [state form]
  (fail "Unexpected interface form" state form))

(defn- consume-keyword
  [state form]
  (consumer (assoc state :consuming :keyword) form))

(defmethod consumer :options
  [state form]
  (cond
    (keyword? form)
    (consume-keyword state form)

    (not (simple-symbol? form))
    (fail "Expected option name symbol" state form)

    (contains? (-> state :option-symbols set) form)
    (fail "Option and argument symbols must be unique" state form)

    :else
    (assoc state
      :symbol form
      :pending true
      :consuming :option-def)))

(defn- append-id
  [form id-symbol]
  (let [id-keyword (-> id-symbol name keyword)]
    (if (vector? form)
      (conj form :id id-keyword)
      ;; Otherwise form is a symbol or a function call list
      (list 'conj form :id id-keyword))))

(defn- valid-definition?
  [form]
  (or (vector? form)                                        ; Normal case
      (symbol? form)                                        ; A symbol may be used when sharing options between commands
      (list? form)))                                        ; Or maybe it's a function call to generate the vector

(defmethod consumer :option-def
  [state option-def]
  (when-not (valid-definition? option-def)
    (fail "Expected option definition" state option-def))

  (let [option-symbol (:symbol state)
        ;; Explicitly add an :id to the option def to ensure that the value can be extracted
        ;; from the parsed :options map correctly via a keyword destructure
        option-def' (append-id option-def option-symbol)]
    (-> state
        (update :command-options conj option-def')
        (update :option-symbols conj option-symbol)
        (dissoc :symbol)
        (assoc :consuming :options
               :pending false))))

(defmethod consumer :arg-def
  ;; A positional argument
  [state arg-def]
  (when-not (valid-definition? arg-def)
    (fail "Expected argument definition" state arg-def))

  (let [arg-symbol (:symbol state)
        arg-def' (append-id arg-def arg-symbol)]
    (-> state
        (update :command-args conj arg-def')
        (update :option-symbols conj arg-symbol)
        (dissoc :symbol)
        (assoc :consuming :args
               :pending false))))

(defmethod consumer :args
  [state form]
  (cond
    (keyword? form)
    (consume-keyword state form)

    (not (simple-symbol? form))
    (fail "Expected argument name symbol" state form)

    (contains? (-> state :option-symbols set) form)
    (fail "Option and argument symbols must be unique" state form)

    :else
    (assoc state
      :symbol form
      :pending true
      :consuming :arg-def)))

(defmethod consumer :keyword
  [state form]
  (when-not (keyword? form)
    (fail "Expected a keyword" state form))

  (when-not (contains? supported-keywords form)
    (fail "Unexpected keyword" state form))

  (assoc state :consuming form
               :pending true))

(defn- complete-keyword
  [state]
  (assoc state :consuming :keyword
               :pending false))

(defn- consume-boolean
  [state k option-key form]
  (when-not (boolean? form)
    (fail (str "Expected boolean after " k) state form))
  (-> state
      (assoc-in [:parse-opts-options option-key] form)
      complete-keyword))

;; :in-order is the deprecated name for :pass-through

(defmethod consumer :in-order
  [state form]
  (consume-boolean state :in-order :pass-through form))

(defmethod consumer :pass-through
  [state form]
  (consume-boolean state :pass-through :pass-through form))

(defmethod consumer :let
  [state form]
  (when-not (and (vector? form)
                 (even? (count form)))
    (fail "Expected a vector of symbol/expression pairs" state form))

  (-> state
      (update :let-forms into form)
      complete-keyword))

(defmethod consumer :command
  [state form]
  (when-not (string? form)
    (fail "Expected string for name of command" state form))

  (-> state
      (assoc :command-name form)
      complete-keyword))

(defmethod consumer :title
  [state form]
  (when-not (string? form)
    (fail "Expected string title for command" state form))

  (-> state
      (assoc :title form)
      complete-keyword))

(defmethod consumer :validate
  [state form]
  (when-not (vector? form)
    (fail "Expected a vector of test/message pairs" state form))

  (when-not (-> form count even?)
    (fail "Expected even number of tests and messages" state form))

  (-> state
      (update :validate-cases into form)
      complete-keyword))

(defn compile-interface
  "Parses the interface forms of a `defcommand` into a command spec; the interface
   defines the options and positional arguments that will be parsed."
  [forms]
  (let [initial-state {:consuming       :options
                       :option-symbols  []
                       :command-options []
                       :command-args    []
                       :let-forms       []
                       :validate-cases  []}
        final-state (reduce consumer
                            initial-state forms)]
    (when (:pending final-state)
      (throw (ex-info "Missing data in interface definitions"
                      {:state final-state
                       :forms forms})))
    (-> final-state
        (dissoc :consuming :pending :symbol)
        (update :command-options conj ["-h" "--help" "This command summary" :id :help]))))

(defn parse-cli
  "Given a command specification (returned from [[compile-interface]]), this is called during
  execution time to convert command line arguments into options. The command map merges new
  keys into the command spec."
  [command-name command-doc command-line-arguments command-spec]
  (cond-let
    :let [{:keys [command-args command-options parse-opts-options]} command-spec
          {:keys [pass-through]
           :or   {pass-through false}} parse-opts-options
          positional-specs (compile-positional-specs command-name command-args)
          extra-cli-opts (cond-> []
                                 pass-through (conj :subcommand :implicit))
          command-map (merge command-spec
                             {:command-name     command-name
                              :positional-specs positional-specs}
                             (apply cli/parse-opts command-line-arguments command-options
                                    :summary-fn summarize-specs
                                    extra-cli-opts))
          {:keys [arguments options]} command-map]

    ;; Check for help first, as otherwise can get needless errors r.e. missing required positional arguments.
    (:help options)
    (do
      (print-summary command-doc command-map)
      (exit 0))

    :let [[positional-arguments arg-errors] (parse-positional-arguments positional-specs arguments)
          errors (concat (:errors command-map)
                         arg-errors)]

    (seq errors)
    (do
      (print-errors errors)
      (exit 1))

    :else
    ;; option and positional argument are verified to have unique symbols, so merge it all together
    (update command-map :options merge positional-arguments)))

(defn- string-matches?
  [s pattern]
  (when s
    (string/includes? (string/lower-case s) pattern)))

(defn- command-match?
  [command search-term]
  (let [{:keys [doc group-doc title command-path]} command]
    (or (string-matches? doc search-term)
        (string-matches? group-doc search-term)
        (string-matches? title search-term)
        (some #(string-matches? % search-term) command-path))))

(defn- collect-subs
  [commands-map *result]
  (doseq [command (vals commands-map)]
    (vswap! *result conj! command)
    (collect-subs (:subs command) *result)))

(defn- collect-commands
  [command-root]
  (let [*result (volatile! (transient []))]
    (collect-subs command-root *result)
    (-> *result deref persistent!)))

(defn- missing-doc
  []
  [(style :missing-doc) "(missing documentation)"])

(defn extract-command-title
  [command-map]
  (or (some-> (:title command-map) markdown/parse-inline)
      (some-> command-map :doc first-sentence markdown/parse-inline)
      (some-> command-map :group-doc first-sentence markdown/parse-inline)
      (when (-> command-map :subs seq)
        (let [{command-count true
               group-count   false} (->> command-map
                                         :subs
                                         vals
                                         ;; Not quite accurate if messy (command and group at same time)
                                         (map #(-> % :fn some?))
                                         frequencies)]
          [:faint
           (when command-count
             (str
               (h/numberword command-count) " "
               (inflect/pluralize-noun command-count "sub-command")))
           (when (and command-count group-count)
             " and ")
           (when group-count
             (list
               (h/numberword group-count) " "
               (inflect/pluralize-noun group-count "sub-group")))]))
      (missing-doc)))

(defn- print-commands
  [command-name-width container-map command-subs recurse?]
  ;; subs is a mix of commands and groups
  (let [sorted-command-maps (->> command-subs
                                 vals
                                 (sort-by :command))
        command-name-width' (or command-name-width
                                (->> sorted-command-maps
                                     (map #(-> % :command count))
                                     (reduce max 0)))
        indent (+ command-name-width' 4)]
    (when container-map
      ;; Don't need to use ansi/wrap because this text is not indented at all
      ;; so the terminal will do a better job wrapping.
      (pout (when recurse? "\n")
            (compose-command-path (:command-path container-map))
            " - "
            (or (some-> container-map :group-doc rebuild-docstring)
                (missing-doc))))

    (when (seq sorted-command-maps)
      (pout "\nCommands:"))

    ;; Commands (including sub-groups) inside this command
    (doseq [{:keys [fn split-command-name] :as command-map} sorted-command-maps]
      (pout
        "  "
        [{:width command-name-width'} [(style :command-path) (format-command-name split-command-name)]]
        ": "
        [(when-not fn (style :subgroup-label))
         (wrap-and-indent indent
                          (extract-command-title command-map))]))

    ;; Recurse and print sub-groups
    (when recurse?
      (->> sorted-command-maps
           (filter #(-> % :subs seq))                       ; Remove commands, leave groups and messy command/groups
           (run! #(print-commands command-name-width' % (:subs %) true))))))

(defn- join-command-path
  [path]
  (string/join " " path))

(defn print-search-results
  [search-term]
  (let [search-term' (-> search-term string/trim string/lower-case)
        {:keys [command-root]} *tool-options*
        all-commands (collect-commands command-root)
        matching-commands (->> (filter #(command-match? % search-term') all-commands)
                               (map #(assoc % :full-command-path (join-command-path (:command-path %)))))]
    (if-not (seq matching-commands)
      (pout "No commands match " [(style :search-term) search-term'])
      (let [command-width (->> matching-commands
                               (map :full-command-path)
                               (map count)
                               (reduce max 0))
            n (count matching-commands)]
        (pout
          (-> n numberword string/capitalize)
          (if (= n 1)
            " command matches "
            " commands match ")
          [(style :search-term) search-term']
          ":" "\n")
        (doseq [{:keys [command-path] :as command} (sort-by :command-path matching-commands)]
          (pout [{:font  (style :command-path)
                  :width command-width}
                 (formatted-command-names command-root command-path)]
                ": "
                (extract-command-title command)))))))

(defn print-tool-help
  [level]
  (let [{tool-doc :doc
         :keys    [tool-name command-root]} *tool-options*]
    (pout "Usage: " [(style :tool-name) tool-name] " [OPTIONS] COMMAND ...")
    (when tool-doc
      (pout "\n"
            (rebuild-docstring tool-doc)))
    (pout "\nOptions:\n"
          ;; The deref is to ensure that ANSI options (--color or --no-color) are honored,
          ;; as the summary is generated to a string before we know for sure; the deref is to
          ;; delay evaluation until *color* is bound one way or the other.
          (-> *tool-options* :tool-summary deref))

    (when-not (= level :none)
      (let [full? (= :all level)
            all-commands (if full? (collect-commands command-root)
                                   command-root)
            command-name-width (when full?
                                 (->> all-commands
                                      (map :command)
                                      (map count)
                                      (apply max 0)))]
        (print-commands command-name-width nil command-root full?)))))

(defn- to-matcher
  "A matcher for string s that is case-insensitive and matches an initial prefix."
  [s]
  (let [re-pattern (str "(?i)" (Pattern/quote s) ".*")
        re (Pattern/compile re-pattern)]
    (fn [input]
      (re-matches re input))))

(defn find-matches
  [s values]
  (let [values' (set values)]
    ;; If can find an exact match, then keep just that
    (if (contains? values' s)
      [s]
      ;; Otherwise, treat s as a match string and find any values that loosely match it.
      (sort (filter (to-matcher s) values')))))

(def ^:private help
  (let [option-style (style :option-name)]
    (list
      [option-style "--help"] " (or " [option-style "-h"] ") to list commands")))

(defn- use-help-message
  [tool-name]
  (list ", use " [(style :tool-name) tool-name] " " help))

(defn- no-command
  [tool-name]
  (abort [(style :tool-name) tool-name] ": no command provided" (use-help-message tool-name)))

(defn- formatter-for
  [command-map]
  (fn [command-name]
    (if-let [value (get-in command-map [command-name :split-command-name])]
      (format-command-name value)
      command-name)))

(defn- incomplete
  [command-path command-map matchable-terms]
  (abort
    (compose-command-path command-path)
    " is incomplete; "
    (compose-list matchable-terms {:formatter (formatter-for command-map)})
    " could follow; use "
    (compose-command-path command-path)
    " "
    help))

(defn- no-match
  [tool-name command-map command-path term matched-terms matchable-terms]
  (let [formatter (formatter-for command-map)
        body (if (-> matched-terms count pos?)
               (list "could match "
                     (compose-list matched-terms {:formatter formatter}))
               (list "is not a command, expected "
                     (compose-list matchable-terms {:formatter formatter})))
        help-suffix (list
                      "; use "
                      (compose-command-path command-path)
                      " "
                      help)]
    (abort
      [(style :no-command-match)
       [(style :tool-name) tool-name] ": "
       [(style :command-path) (interpose " " command-path)]
       (when (seq command-path) " ")
       [(style :unknown-term) term]]
      " "
      body
      help-suffix)))

(defn dispatch
  [{:keys [command-root arguments tool-name pre-invoke] :as options}]
  (binding [*tool-options* options]
    (let [command-name (first arguments)]
      (if (or (nil? command-name)
              (string/starts-with? command-name "-"))
        (no-command tool-name)
        (loop [command-path []
               term command-name
               remaining-args (next arguments)
               container-map nil
               commands-map command-root
               invoke-last-command-fn nil]
          (cond-let
            (#{"-h" "--help"} term)
            (do
              (print-commands nil container-map commands-map false)
              ;; This is the ugly mixed case where its a group and a command; we present
              ;; the group first then the command.
              (when invoke-last-command-fn
                (println)
                (invoke-last-command-fn))
              (exit 0))

            :let [possible-commands commands-map
                  matchable-terms (keys possible-commands)]

            ;; Options start with a '-', but we're still looking for commands
            (or (nil? term)
                (string/starts-with? term "-"))
            ;; In messy mode, this lets us backtrack to the containing command (which is also a group, that's
            ;; why we call it messy) and invoke it as a command now that know the next term doesn't identify
            ;; another command or group.
            (if invoke-last-command-fn
              (invoke-last-command-fn)
              (incomplete command-path commands-map matchable-terms))

            :let [matched-terms (find-matches term matchable-terms)
                  match-count (count matched-terms)]

            (not= 1 match-count)
            ;; Likewise, if the next term doesn't look like an option, but doesn't match a nested command or group
            ;; then it must be a positional argument to the container command (that's also a messy group).
            (if invoke-last-command-fn
              (invoke-last-command-fn)
              (no-match tool-name possible-commands command-path term matched-terms matchable-terms))

            ;; Exactly one match
            :let [matched-term (first matched-terms)
                  matched-command (get possible-commands matched-term)]

            (:fn matched-command)
            (let [invoke-command #(binding [*command-map* matched-command]
                                    (when pre-invoke
                                      (pre-invoke matched-command remaining-args))
                                    (apply (-> matched-command :fn requiring-resolve) remaining-args))]
              ;; It's a command, but has :subs, so it's also a group (this is the "messy" scenario)
              (if (-> matched-command :subs seq)
                (recur (:command-path matched-command)
                       (first remaining-args)
                       (rest remaining-args)
                       matched-command
                       (:subs matched-command)
                       invoke-command)
                (invoke-command)))

            ;; Otherwise, it was a command group.
            :else
            (recur (:command-path matched-command)
                   (first remaining-args)
                   (rest remaining-args)
                   matched-command
                   (:subs matched-command)
                   invoke-last-command-fn))))))
  nil)

(defn command-map?
  [arguments]
  (and (= 1 (count arguments))
       (-> arguments first map?)))

(defn default-tool-name
  []
  (when-let [path (System/getProperty "babashka.file")]
    (-> path io/file .getName)))

(defn invert-tests-in-validate-cases
  [validate-cases]
  (->> validate-cases
       (partition 2)
       (mapcat (fn [[test expr]]
                 [(list not test) expr]))))

(defn- cli-tools-command
  [command-var]
  (let [{:keys  [doc]
         ::keys [command-name title]} (meta command-var)]
    (when command-name
      (cond->
        {:fn      (symbol command-var)
         ;; Commands have a full :doc and an optional short :title
         ;; (the title defaults to the first sentence of the :doc
         ;; if not provided)
         :doc     doc
         :command command-name}
        title (assoc :title title)))))

(defn- bb-cli-command
  [command-var]
  (let [{:keys              [doc]
         :org.babashka/keys [cli]} (meta command-var)
        {:keys [command title]} cli
        command-name (or command (-> command-var meta :name str))]
    (when cli
      (cond-> {:fn                      'net.lewisship.cli-tools.bb-cli/wrapper
               :org.babashka.cli/cli-fn (symbol command-var)
               :doc                     doc
               :command                 command-name}
              title (assoc :title title)))))

(defn- collect-nested-commands
  [path in-namespace]
  (require in-namespace)
  (let [ns-vals (->> in-namespace
                     find-ns
                     ns-publics
                     vals)]
    (reduce (fn [m command-var]
              (let [command (or (cli-tools-command command-var)
                                (bb-cli-command command-var))
                    command-name (:command command)]
                (cond-> m
                        command-name (assoc command-name
                                            (assoc command
                                              :command-path (conj path command-name))))))
            {}
            ns-vals)))

(defn- split-command-name
  [command-name prefix-length]
  (if (= prefix-length (count command-name))
    command-name
    [(subs command-name 0 prefix-length)
     (subs command-name prefix-length)]))

(defn- build-command-group
  [descriptor path command]
  (let [{:keys [namespaces doc groups]} descriptor
        path' (if (nil? path)
                []
                (conj path command))
        direct-commands (->> namespaces
                             (map #(collect-nested-commands path' %))
                             (reduce merge {}))
        ;; Mix in nested groups to form the subs for this group
        subs (reduce-kv
               (fn [commands group-command group-descriptor]
                 (update commands group-command merge
                         (build-command-group group-descriptor path' group-command)))
               direct-commands
               groups)
        prefix-lengths (-> (reduce trie/add nil (keys subs))
                           trie/invert
                           (update-vals count))
        subs' (reduce-kv (fn [subs command-name prefix-length]
                           (assoc-in subs [command-name :split-command-name]
                                     (split-command-name command-name prefix-length)))
                         subs
                         prefix-lengths)
        doc' (or doc
                 (some #(-> % find-ns meta :doc) namespaces))]
    (cond-> {:command      command
             :command-path path'
             :subs         subs'}
            ; groups have just :group-doc, no :title
            doc' (assoc :group-doc doc'))))

(defn build-command-root
  [tool-name dispatch-options]
  (let [{:keys [transformer]} dispatch-options
        ;; options are also the root descriptor for the built-in namespace
        root (-> dispatch-options
                 (update :namespaces conj 'net.lewisship.cli-tools.builtins)
                 (build-command-group nil tool-name)
                 :subs)]
    (cond->> root
             transformer (transformer dispatch-options))))

(def version-tool-option
  "Tool option added when dispatch is given a :version."
  ["-V" "--version" "Display version"])

(def default-tool-options
  "Default tool command line options."
  [["-C" "--color" "Enable ANSI color output"]
   ["-N" "--no-color" "Disable ANSI color output"]
   ["-h" "--help" "This command summary"]])
