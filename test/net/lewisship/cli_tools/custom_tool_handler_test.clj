(ns net.lewisship.cli-tools.custom-tool-handler-test
  (:require [clj-commons.ansi :as ansi]
            [clojure.test :refer [deftest is use-fixtures]]
            [matcher-combinators.test :refer [match?]]
            [net.lewisship.cli-tools :as cli-tools]
            [net.lewisship.cli-tools.alt-handler :as alt-handler]
            [net.lewisship.cli-tools.test :refer [capture-result]]))

(cli-tools/set-prevent-exit! true)

(use-fixtures :once
              (fn [f]
                (binding [ansi/*color-enabled* true]
                  (f))))

(deftest can-provide-an-alternative-handler
  (is (match? {:status 0
               :out    (slurp "test-resources/alt-tool-help.txt")}
              (capture-result
                (alt-handler/-main "-h")))))

(deftest can-implement-tool-level-options
  (is (= "Global state: Success!\n"
         (with-out-str (alt-handler/-main "-g" "Success!" "print")))))
