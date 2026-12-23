(ns ^:no-doc net.lewisship.cli-tools.trie
  "Trie structure - internal use only, subject to change.")

(defn- add*
  [trie depth value]
  (let [k (nth value depth)
        sub-trie (get trie k)]
    (cond
      (nil? sub-trie)
      (assoc trie k value)

      (map? sub-trie)
      (update trie k add* (inc depth) value)

      (= (inc depth) (count sub-trie))
      (let [new-trie (add* {::exact sub-trie}
                           (inc depth)
                           value)]
        (assoc trie k new-trie))

      :else
      ; a value - convert it to a sub-trie and add
      (let [depth' (inc depth)
            new-trie (-> {}
                         (add* depth' sub-trie)
                         (add* depth' value))]
        (assoc trie k new-trie)))))

(defn add
  "Adds a value to an existing trie, or to nil.  Returns the trie with the value added
  
  Values are typically strings, but the actual constraint is that they respond to `nth` and `count`.
  "
  [trie value]
  (add* trie 0 value))

(defn- invert*
  [ks trie result]
  (if-not (map? trie)
    (assoc result trie ks)
    (reduce-kv (fn [result k sub-trie]
                 (invert* (if (= k ::exact)
                            ks
                            (conj ks k))
                          sub-trie result))
               result
               trie)))

(defn invert
  "Converts a trie into a map of the trie's values to the key paths for each value."
  [trie]
  (invert* [] trie {}))

(comment

  (-> nil
      (add "fred")
      (add "barney")
      (add "francis")
      (add "wilma")
      (add "frankie")
      invert)


  (-> nil
      (add "fred")
      (add "fredflintstone")
      (add "barney")
      invert)
  )
