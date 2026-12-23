(ns net.lewisship.cli-tools.trie-test
  (:require [clojure.test :refer [deftest is]]
            [net.lewisship.cli-tools.trie :refer [add invert]]))

(defn- attempt
  [& values]
  (-> (reduce add nil values)
      invert
      (update-vals #(apply str %))))

(deftest simple-prefix
  (is (= {"fred"   "fre"
          "frank"  "fra"
          "barney" "b"}
         (attempt "fred" "frank" "barney"))))

(deftest exact-prefix
  (is (= {"fred"           "fred"
          "fredflintstone" "fredf"
          "barney"         "bar"
          "bambam"         "bam"}
         (attempt "fred" "fredflintstone" "bambam" "barney"))))
