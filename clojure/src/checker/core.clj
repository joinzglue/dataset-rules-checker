(ns checker.core
  "Точка входа Clojure-модуля: обмен с Python через JSON-файлы."
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [checker.engine :as engine]
            [checker.rules :as rules])
  (:gen-class))

(defn- read-request-file [path]
  (let [content (try
                  (with-open [r (io/reader path :encoding "UTF-8")]
                    (slurp r))
                  (catch Exception e
                    (throw (ex-info (str "Не удалось прочитать файл запроса '" path "': " (.getMessage e))
                                    {:type :request-error}))))
        cleaned (if (str/starts-with? content "\uFEFF")
                  (subs content 1)
                  content)
        raw     (try
                  (json/read-str cleaned)
                  (catch Exception e
                    (throw (ex-info (str "Некорректный синтаксис JSON в файле запроса: " (.getMessage e))
                                    {:type :request-error}))))]
    (when-not (map? raw)
      (throw (ex-info "Корень файла запроса должен быть объектом JSON." {:type :request-error})))
    (let [rules-path (get raw "rules_path")]
      (when-not (and (string? rules-path) (not (str/blank? rules-path)))
        (throw (ex-info "В файле запроса отсутствует корректный путь к правилам ('rules_path')."
                        {:type :request-error}))))
    raw))

(defn- write-response-file [path response]
  (try
    (when-let [parent (.getParentFile (io/file path))]
      (.mkdirs parent))
    (with-open [w (io/writer path :encoding "UTF-8")]
      (json/write response w :escape-unicode false :escape-slash false))
    (catch Exception e
      (throw (ex-info (str "Не удалось записать файл ответа '" path "': " (.getMessage e))
                      {:type :io-error})))))

(defn process-files
  "Читает JSON-запрос, проверяет данные по указанным правилам и записывает JSON-ответ."
  [request-path response-path]
  (let [request  (read-request-file request-path)
        ruleset  (rules/load-rules (get request "rules_path"))
        response (engine/evaluate ruleset request)]
    (write-response-file response-path response)
    response))

(defn -main
  "Точка входа для запуска из командной строки: clojure -M:run <запрос.json> <ответ.json>."
  [& args]
  (when (not= (count args) 2)
    (binding [*out* *err*]
      (println "Использование: clojure -M:run <файл_запроса.json> <файл_ответа.json>")
      (flush))
    (System/exit 1))
  (let [[request-path response-path] args]
    (try
      (process-files request-path response-path)
      (catch clojure.lang.ExceptionInfo e
        (binding [*out* *err*]
          (println (ex-message e))
          (flush))
        (System/exit 1))
      (catch Throwable e
        (binding [*out* *err*]
          (println (str "Внутренняя ошибка модуля Clojure: " (.getMessage e)))
          (flush))
        (System/exit 1))))
  (System/exit 0))
