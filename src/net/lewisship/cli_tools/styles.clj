(ns net.lewisship.cli-tools.styles
  "Defines styles (ANSI fonts) for output from cli-tools."
  {:added "0.16.0"}
  (:require [clj-commons.ansi :as ansi]
            [clojure.edn :as edn]))

(def default-styles
  {:invalid-input       :yellow
   :possible-completion :italic
   :default-value       :bold
   :error-label         :bold.red
   :tool-name           :bold.green
   :command-path        :bold.green
   :option-label        :bold
   :option-default      :italic
   :parse-error         :red
   :missing-doc         :yellow.italic
   ; Prefix of command/group name that uniquely identifies it
   :command-prefix      :underlined
   ; Remainder of command/group name after prefix
   :command-suffix      nil
   :command             :bold
   :subgroup-label      :italic
   :search-term         :italic
   :option-name         :bold.green
   :no-command-match    :bold
   :unknown-term        :red
   :markdown-bold       :bold
   :markdown-italic     :italic
   :markdown-code       :cyan})

(def ^:dynamic *style-overrides* nil)

(def ^:private *env-styles
  (delay
    (try
      (some-> (System/getenv "CLI_TOOLS_STYLES")
              edn/read-string)
      (catch Exception e
        (ansi/perr [:yellow "WARNING: Could not parse environment var CLI_TOOLS_STYLES"])))))

(defn style
  "Retrieves a style; searches in *default-styles* first,
  then the parsed CLI_TOOLS_STYLES env var, then default styles."
  [k]
  (let [value (or (get *style-overrides* k)
                  (get @*env-styles k)
                  (get default-styles k))]
    (if (= value :none)
      nil
      value)))
