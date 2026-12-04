(ns net.lewisship.cli-tools.markdown-test
  (:require [clojure.test :refer [deftest is are]]
            [net.lewisship.cli-tools.markdown :as markdown]))

(deftest plain-text-is-unchanged
  (is (= '("just plain text, nothing special")
         (markdown/parse-inline "just plain text, nothing special"))))

(deftest nil-and-blank-text
  (is (= '(nil) (markdown/parse-inline nil)))
  (is (= '("") (markdown/parse-inline "")))
  (is (= '("   ") (markdown/parse-inline "   "))))

(deftest bold-variants
  (are [text expected] (= expected (markdown/parse-inline text))
    "**bold**" '([:bold "bold"])
    "__bold__" '([:bold "bold"])
    "a **bold** b" '("a " [:bold "bold"] " b")
    "a __bold__ b" '("a " [:bold "bold"] " b")
    "**two** **spans**" '([:bold "two"] " " [:bold "spans"])))

(deftest italic-variants
  (are [text expected] (= expected (markdown/parse-inline text))
    "*italic*" '([:italic "italic"])
    "_italic_" '([:italic "italic"])
    "a *italic* b" '("a " [:italic "italic"] " b")
    "a _italic_ b" '("a " [:italic "italic"] " b")))

(deftest inline-code
  (is (= '("Use " [:cyan "--flag"] " please")
         (markdown/parse-inline "Use `--flag` please"))))

(deftest underscore-italic-respects-word-boundaries
  ;; Identifiers using snake_case, or environment-variable style names, should
  ;; not be misinterpreted as italic markup.
  (is (= '("snake_case_name and ENV_VAR_NAME are untouched")
         (markdown/parse-inline "snake_case_name and ENV_VAR_NAME are untouched")))

  (is (= '("a " [:italic "b"] " c_d")
         (markdown/parse-inline "a _b_ c_d"))))

(deftest mixed-markdown
  (is (= '("Some " [:bold "bold"] " and " [:italic "italic"] " and " [:cyan "code"] ".")
         (markdown/parse-inline "Some **bold** and *italic* and `code`."))))

(deftest split-blocks-basic
  (is (= [{:type :text :lines ["Intro." ""]}
          {:type :code :lines ["(+ 1 2)"]}
          {:type :text :lines ["" "Outro."]}]
         (markdown/split-blocks ["Intro." "" "```clojure" "(+ 1 2)" "```" "" "Outro."]))))

(deftest split-blocks-no-fence
  (is (= [{:type :text :lines ["Just text." "More text."]}]
         (markdown/split-blocks ["Just text." "More text."]))))

(deftest split-blocks-unterminated-fence-becomes-code
  (is (= [{:type :text :lines ["Intro."]}
          {:type :code :lines ["line1" "line2"]}]
         (markdown/split-blocks ["Intro." "```" "line1" "line2"]))))

(deftest split-blocks-fence-may-have-language-tag
  (is (= [{:type :code :lines ["x"]}]
         (markdown/split-blocks ["```clojure" "x" "```"]))))

(deftest split-blocks-empty-fenced-block-produces-no-code-block
  (is (= [{:type :text :lines ["a"]}
          {:type :text :lines ["b"]}]
         (markdown/split-blocks ["a" "```" "```" "b"]))))
