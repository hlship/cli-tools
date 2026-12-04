(ns net.lewisship.markdown-demo-ns
  "A dedicated namespace (kept separate from net.lewisship.cli-tools-test) for a command
  used to test end-to-end Markdown rendering support, without affecting other tests that
  enumerate every command defined in net.lewisship.cli-tools-test."
  (:require [net.lewisship.cli-tools :refer [defcommand]]))

(defcommand markdown-demo
  "Demonstrates **bold** and *italic* text, and `inline code`.

  ```
  (+ 1 2)
  ```"
  [flag ["-f" "--flag" "A **bold** flag description"]]
  flag)
