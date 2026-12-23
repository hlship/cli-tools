# Styling cli-tools

Beauty is in the eye of the beholder; `cli-tools` makes a default
set of choices for what kind of colors and fonts to use
for its output, but this can be overridden.

Styles are defined by two vars in namespace `net.lewisship.cli-tools.styles`; each is a
map from a usage name (such as :tool-name-label) to a
[font definition](https://cljdoc.org/d/org.clj-commons/pretty/3.6.7/api/clj-commons.ansi#compose).

* `*style-overrides*` contains local overrides  (and is dynamic)
* Environment variable `CLI_TOOLS_STYLES` is parsed as an EDN map
* `default-styles` are the defaults for all usages

The most common usages to override are:

- :tool-name (default :bold.green) used when writing the name of the tool itself
- :command-path (default :bold.green) used when writing the command path
- :command-prefix (default :underlined) decorates the initial characters of a command the uniquely identify it

In an override, the special value :none is converted to nil; :none is used to prevent a search to the next
level.

Example:

```clojure
    (binding [style/*style-overrides* {:tool-name :inverse.bold}]
      (cli-tools/dispatch {...}))

```
