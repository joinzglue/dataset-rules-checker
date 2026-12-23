(ns checker.rules
  "Загрузка и предварительная проверка файлов правил в формате JSON."
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.util Locale]
           [java.util.regex Pattern PatternSyntaxException]))

(def ^:private valid-scopes
  #{"record" "exact-group" "fuzzy-group" "dataset"})

(def ^:private valid-severities
  #{"error" "warning"})

(def ^:private fixed-severities
  {"empty-text"          "error"
   "invalid-label"       "warning"
   "duplicate"           "error"
   "label-conflict"      "warning"
   "near-duplicate"      "error"
   "near-label-conflict" "warning"
   "class-imbalance"     "warning"})

(def ^:private scope-fields
  {"record"      {"text" :string
                  "label" :string}
   "exact-group" {"count" :number
                  "distinct_labels" :number
                  "distinct_texts" :number}
   "fuzzy-group" {"count" :number
                  "distinct_labels" :number
                  "distinct_texts" :number}
   "dataset"     {"class" :string
                  "class_share" :number
                  "class_count" :number}})

(def ^:private reserved-param-names
  (into #{"classes"} (mapcat keys (vals scope-fields))))

(def ^:private type-names
  {:number  "число"
   :boolean "логическое значение"
   :string  "строка"
   :list    "список"})

(def ^:private allowed-root-keys #{"classes" "params" "rules"})
(def ^:private required-rule-keys ["code" "scope" "severity" "when" "message"])
(def ^:private allowed-rule-keys (set required-rule-keys))

(defn- type-name [t]
  (get type-names t (name t)))

(defn- rules-error
  ([msg] (ex-info msg {:type :rules-error}))
  ([msg data] (ex-info msg (assoc data :type :rules-error))))

(defn- infer-param-type [k v]
  (cond
    (number? v)  :number
    (boolean? v) :boolean
    (string? v)  :string
    (and (vector? v) (every? string? v)) :list
    :else (throw (rules-error
                  (str "Параметр '" k "' имеет неподдерживаемый тип значения "
                       "(допускаются число, логическое значение, строка или список строк).")))))

(defn- validate-classes [raw]
  (when (contains? raw "classes")
    (let [classes (get raw "classes")]
      (when-not (and (vector? classes) (seq classes))
        (throw (rules-error "Раздел 'classes' должен быть непустым списком строк.")))
      (doseq [c classes]
        (when-not (and (string? c) (not (str/blank? c)))
          (throw (rules-error "Каждый элемент списка 'classes' должен быть непустой строкой."))))
      (when (not= (count classes) (count (distinct classes)))
        (throw (rules-error "В списке 'classes' не должно быть повторяющихся названий.")))
      classes)))

(defn- validate-params [raw]
  (if-not (contains? raw "params")
    {:params {} :param-types {}}
    (let [params (get raw "params")]
      (when-not (map? params)
        (throw (rules-error "Раздел 'params' должен быть объектом JSON.")))
      (let [param-types
            (reduce-kv
             (fn [acc k v]
               (when-not (and (string? k) (not (str/blank? k)))
                 (throw (rules-error "Имя параметра в 'params' должно быть непустой строкой.")))
               (when (contains? reserved-param-names k)
                 (throw (rules-error
                         (str "Имя параметра '" k "' совпадает со встроенным именем поля."))))
               (assoc acc k (infer-param-type k v)))
             {}
             params)]
        {:params params :param-types param-types}))))

(defn- check-arity! [op args expected min-only? rule-label]
  (let [n (count args)]
    (if min-only?
      (when (< n expected)
        (throw (rules-error
                (str rule-label ": операция '" op "' требует не менее " expected
                     " аргументов, передано " n "."))))
      (when (not= n expected)
        (let [noun (if (= expected 1) "1 аргумент" (str expected " аргумента"))]
          (throw (rules-error
                  (str rule-label ": операция '" op "' требует ровно " noun
                       ", передано " n "."))))))))

(defn- validate-quote [args rule-label]
  (check-arity! "quote" args 1 false rule-label)
  (let [x (first args)]
    (cond
      (string? x) :string
      (and (vector? x) (every? #(or (string? %) (number? %) (boolean? %)) x)) :list
      :else (throw (rules-error
                    (str rule-label ": операция 'quote' принимает только строку или список простых значений."))))))

(defn- validate-regex-literal [arg rule-label]
  (when-not (and (vector? arg) (= (count arg) 2) (= (first arg) "quote") (string? (second arg)))
    (throw (rules-error
            (str rule-label ": второй аргумент операции 'matches' должен быть строкой в quote: [\"quote\", \"шаблон\"]."))))
  (let [pattern (second arg)]
    (try
      (Pattern/compile pattern)
      (catch PatternSyntaxException e
        (throw (rules-error
                (str rule-label ": некорректное регулярное выражение '" pattern "': " (.getDescription e))))))))

(defn- infer-expr-type [expr env has-classes? rule-label]
  (cond
    (number? expr)  :number
    (boolean? expr) :boolean

    (string? expr)
    (cond
      (= expr "classes")
      (if has-classes?
        :list
        (throw (rules-error
                (str rule-label ": используется имя 'classes', но список классов не задан в файле правил."))))

      (contains? env expr)
      (get env expr)

      :else
      (throw (rules-error
              (str rule-label ": неизвестное имя '" expr
                   "' (недоступно для этой области проверки и не задано среди параметров)."))))

    (vector? expr)
    (do
      (when (empty? expr)
        (throw (rules-error (str rule-label ": пустое выражение []."))))
      (let [[op & args] expr]
        (when-not (string? op)
          (throw (rules-error (str rule-label ": имя операции должно быть строкой."))))
        (case op
          "quote"
          (validate-quote args rule-label)

          ("=" "!=")
          (do
            (check-arity! op args 2 false rule-label)
            (let [t1 (infer-expr-type (first args) env has-classes? rule-label)
                  t2 (infer-expr-type (second args) env has-classes? rule-label)]
              (when (not= t1 t2)
                (throw (rules-error
                        (str rule-label ": операция '" op "' требует аргументы одного типа, получены: "
                             (type-name t1) " и " (type-name t2) "."))))
              :boolean))

          ("<" "<=" ">" ">=")
          (do
            (check-arity! op args 2 false rule-label)
            (let [t1 (infer-expr-type (first args) env has-classes? rule-label)
                  t2 (infer-expr-type (second args) env has-classes? rule-label)]
              (when-not (and (= t1 :number) (= t2 :number))
                (throw (rules-error
                        (str rule-label ": операция '" op "' принимает только числа, получены: "
                             (type-name t1) " и " (type-name t2) "."))))
              :boolean))

          "in"
          (do
            (check-arity! op args 2 false rule-label)
            (let [t1 (infer-expr-type (first args) env has-classes? rule-label)
                  t2 (infer-expr-type (second args) env has-classes? rule-label)]
              (when-not (and (= t1 :string) (= t2 :list))
                (throw (rules-error
                        (str rule-label ": операция 'in' принимает строку и список, получены: "
                             (type-name t1) " и " (type-name t2) "."))))
              :boolean))

          "matches"
          (do
            (check-arity! op args 2 false rule-label)
            (let [t1 (infer-expr-type (first args) env has-classes? rule-label)]
              (when (not= t1 :string)
                (throw (rules-error
                        (str rule-label ": первый аргумент операции 'matches' должен быть строкой, получено: "
                             (type-name t1) "."))))
              (validate-regex-literal (second args) rule-label)
              :boolean))

          "length"
          (do
            (check-arity! op args 1 false rule-label)
            (let [t1 (infer-expr-type (first args) env has-classes? rule-label)]
              (when (not= t1 :string)
                (throw (rules-error
                        (str rule-label ": операция 'length' принимает строку, получено: "
                             (type-name t1) "."))))
              :number))

          ("and" "or")
          (do
            (check-arity! op args 2 true rule-label)
            (doseq [arg args]
              (let [t (infer-expr-type arg env has-classes? rule-label)]
                (when (not= t :boolean)
                  (throw (rules-error
                          (str rule-label ": операция '" op "' принимает только логические значения, получено: "
                               (type-name t) "."))))))
            :boolean)

          "not"
          (do
            (check-arity! op args 1 false rule-label)
            (let [t1 (infer-expr-type (first args) env has-classes? rule-label)]
              (when (not= t1 :boolean)
                (throw (rules-error
                        (str rule-label ": операция 'not' принимает логическое значение, получено: "
                             (type-name t1) "."))))
              :boolean))

          (throw (rules-error (str rule-label ": неизвестная операция '" op "'."))))))

    :else
    (throw (rules-error (str rule-label ": недопустимый элемент в выражении.")))))

(defn- validate-template! [template env rule-label]
  (when-not (string? template)
    (throw (rules-error (str rule-label ": поле 'message' должно быть строкой."))))
  (let [len (count template)]
    (loop [i 0]
      (when (< i len)
        (let [ch (.charAt ^String template i)]
          (cond
            (= ch \{)
            (let [close-idx (.indexOf ^String template "}" (inc i))]
              (when (= close-idx -1)
                (throw (rules-error (str rule-label ": незакрытая '{' в шаблоне сообщения."))))
              (let [placeholder (subs template (inc i) close-idx)]
                (when (or (str/blank? placeholder) (str/includes? placeholder "{"))
                  (throw (rules-error (str rule-label ": некорректная подстановка '{" placeholder "}' в шаблоне сообщения."))))
                (when-not (contains? env placeholder)
                  (throw (rules-error
                          (str rule-label ": неизвестное имя '{" placeholder "}' в шаблоне сообщения."))))
                (when (= (get env placeholder) :list)
                  (throw (rules-error
                          (str rule-label ": список '{" placeholder "}' нельзя подставлять в шаблон сообщения.")))))
              (recur (inc close-idx)))

            (= ch \})
            (throw (rules-error (str rule-label ": лишняя закрывающая '}' в шаблоне сообщения.")))

            :else
            (recur (inc i))))))))

(defn- validate-rule [idx raw-rule param-types has-classes?]
  (let [base-label (str "Правило #" (inc idx))]
    (when-not (map? raw-rule)
      (throw (rules-error (str base-label ": правило должно быть объектом JSON."))))
    (doseq [k required-rule-keys]
      (when-not (contains? raw-rule k)
        (throw (rules-error (str base-label ": отсутствует обязательный ключ '" k "'.")))))
    (doseq [k (keys raw-rule)]
      (when-not (contains? allowed-rule-keys k)
        (throw (rules-error (str base-label ": неизвестный ключ '" k "'.")))))
    (let [code     (get raw-rule "code")
          scope    (get raw-rule "scope")
          severity (get raw-rule "severity")
          when-exp (get raw-rule "when")
          message  (get raw-rule "message")]
      (when-not (and (string? code) (not (str/blank? code)))
        (throw (rules-error (str base-label ": ключ 'code' должен быть непустой строкой."))))
      (let [rule-label (str base-label " ('" code "')")]
        (when-not (contains? valid-scopes scope)
          (throw (rules-error (str rule-label ": неизвестная область проверки '" scope "'."))))
        (when-not (contains? valid-severities severity)
          (throw (rules-error (str rule-label ": неизвестный уровень важности '" severity "'."))))
        (when-let [expected (get fixed-severities code)]
          (when (not= severity expected)
            (throw (rules-error
                    (str rule-label ": для кода '" code "' уровень важности закреплён как '" expected
                         "', указан '" severity "'.")))))
        (when (and (= scope "dataset") (not has-classes?))
          (throw (rules-error
                  (str rule-label ": правило для всего набора данных требует указать раздел 'classes'."))))
        (let [env (merge (get scope-fields scope) param-types)
              expr-type (infer-expr-type when-exp env has-classes? rule-label)]
          (when (not= expr-type :boolean)
            (throw (rules-error
                    (str rule-label ": условие 'when' должно возвращать логическое значение, получено: "
                         (type-name expr-type) "."))))
          (validate-template! message env rule-label)
          {:code     code
           :scope    scope
           :severity severity
           :when     when-exp
           :message  message})))))

(defn validate-ruleset
  "Проверяет разобранную структуру правил и возвращает нормализованный набор правил."
  [raw]
  (when-not (map? raw)
    (throw (rules-error "Корень файла правил должен быть объектом JSON.")))
  (doseq [k (keys raw)]
    (when-not (contains? allowed-root-keys k)
      (throw (rules-error (str "Неизвестный ключ верхнего уровня '" k "' в файле правил.")))))
  (when-not (contains? raw "rules")
    (throw (rules-error "В файле правил отсутствует обязательный раздел 'rules'.")))
  (let [raw-rules (get raw "rules")]
    (when-not (vector? raw-rules)
      (throw (rules-error "Раздел 'rules' должен быть списком правил.")))
    (let [classes (validate-classes raw)
          {:keys [params param-types]} (validate-params raw)
          has-classes? (some? classes)
          rules (vec (map-indexed #(validate-rule %1 %2 param-types has-classes?) raw-rules))]
      {:classes classes
       :params  params
       :rules   rules})))

(defn parse-rules-json
  "Разбирает JSON-строку с правилами и проверяет её корректность."
  [json-str]
  (let [cleaned (if (str/starts-with? json-str "\uFEFF")
                  (subs json-str 1)
                  json-str)
        raw (try
              (json/read-str cleaned)
              (catch Exception e
                (throw (rules-error (str "Некорректный синтаксис JSON в файле правил: " (.getMessage e))))))]
    (validate-ruleset raw)))

(defn load-rules-file
  "Читает файл правил в кодировке UTF-8 и проверяет его структуру, типы и шаблоны."
  [path]
  (let [content (try
                  (with-open [r (io/reader path :encoding "UTF-8")]
                    (slurp r))
                  (catch Exception e
                    (throw (rules-error (str "Не удалось прочитать файл правил '" path "': " (.getMessage e))))))]
    (parse-rules-json content)))

(defn- values-equal? [a b]
  (if (and (number? a) (number? b))
    (== a b)
    (= a b)))

(defn- unicode-length [^String s]
  (.codePointCount s 0 (.length s)))

(defn- compile-expr [expr params classes]
  (cond
    (number? expr)  (constantly expr)
    (boolean? expr) (constantly expr)

    (string? expr)
    (cond
      (= expr "classes")      (constantly classes)
      (contains? params expr) (constantly (get params expr))
      :else                   (fn [ctx] (get ctx expr)))

    (vector? expr)
    (let [[op & args] expr]
      (case op
        "quote"
        (constantly (first args))

        "="
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx] (values-equal? (f1 ctx) (f2 ctx))))

        "!="
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx] (not (values-equal? (f1 ctx) (f2 ctx)))))

        "<"
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx] (< (f1 ctx) (f2 ctx))))

        "<="
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx] (<= (f1 ctx) (f2 ctx))))

        ">"
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx] (> (f1 ctx) (f2 ctx))))

        ">="
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx] (>= (f1 ctx) (f2 ctx))))

        "in"
        (let [f1 (compile-expr (first args) params classes)
              f2 (compile-expr (second args) params classes)]
          (fn [ctx]
            (let [v (f1 ctx)]
              (boolean (some #(= v %) (f2 ctx))))))

        "matches"
        (let [f1 (compile-expr (first args) params classes)
              pattern (Pattern/compile (second (second args)))]
          (fn [ctx] (boolean (re-find pattern (f1 ctx)))))

        "length"
        (let [f1 (compile-expr (first args) params classes)]
          (fn [ctx] (unicode-length (f1 ctx))))

        "and"
        (let [fns (mapv #(compile-expr % params classes) args)]
          (fn [ctx] (boolean (every? #(% ctx) fns))))

        "or"
        (let [fns (mapv #(compile-expr % params classes) args)]
          (fn [ctx] (boolean (some #(% ctx) fns))))

        "not"
        (let [f1 (compile-expr (first args) params classes)]
          (fn [ctx] (not (f1 ctx))))))))

(defn- format-value [v]
  (cond
    (integer? v) (str v)
    (number? v)  (-> (String/format Locale/US "%.1f" (object-array [(double v)]))
                     (str/replace "." ","))
    (nil? v)     ""
    :else        (str v)))

(defn- split-template [template params]
  (let [len (count template)]
    (loop [i 0
           acc []]
      (if (>= i len)
        acc
        (let [open-idx (.indexOf ^String template "{" i)]
          (if (= open-idx -1)
            (conj acc [:text (subs template i)])
            (let [close-idx (.indexOf ^String template "}" (inc open-idx))
                  acc (if (> open-idx i)
                        (conj acc [:text (subs template i open-idx)])
                        acc)
                  placeholder (subs template (inc open-idx) close-idx)
                  part (if (contains? params placeholder)
                         [:text (format-value (get params placeholder))]
                         [:field placeholder])]
              (recur (inc close-idx) (conj acc part)))))))))

(defn- compile-template [template params]
  (let [parts (split-template template params)]
    (if (every? #(= :text (first %)) parts)
      (constantly (apply str (map second parts)))
      (fn [ctx]
        (apply str
               (map (fn [[kind val]]
                      (if (= kind :text)
                        val
                        (format-value (get ctx val))))
                    parts))))))

(defn compile-ruleset
  "Компилирует проверенный набор правил в готовые функции проверки и формирования сообщений."
  [{:keys [classes params rules]}]
  {:classes classes
   :params  params
   :rules   (mapv (fn [{:keys [code scope severity when message]}]
                    {:code     code
                     :scope    scope
                     :severity severity
                     :pred     (compile-expr when params classes)
                     :render   (compile-template message params)})
                  rules)})

(defn compile-rules-json
  "Разбирает JSON-строку, проверяет правила и компилирует их."
  [json-str]
  (compile-ruleset (parse-rules-json json-str)))

(defn load-rules
  "Читает файл правил в UTF-8, проверяет его и возвращает скомпилированный набор правил."
  [path]
  (compile-ruleset (load-rules-file path)))
