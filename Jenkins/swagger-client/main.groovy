import groovy.json.JsonSlurperClassic
import groovy.json.JsonOutput
import groovy.transform.Field

// Default values
@Field String DEFAULT_REPO     = 'https://github.com/Lifailon/rudocs.git'
@Field String DEFAULT_BRANCH   = 'main'
@Field String DEFAULT_FILE     = 'Docker-Compose/api-stack/docs/httpbin.json'
@Field String DEFAULT_BASE_URL = 'https://httpbingo.org'

// Список методов запроса
@Field List HTTP_METHODS = [
    'GET',
    'POST',
    'PUT',
    'PATCH',
    'DELETE'
]

// Разворачивает локальную ссылку вида "#/definitions/Pet" в объект
@NonCPS
def deref(node, spec) {
    // Счетчик защищает от зацикливания ссылок друг на друга
    int hops = 0
    while (node instanceof Map && node.get('$ref')?.toString()?.startsWith('#/') && hops++ < 20) {
        def current = spec
        for (part in node.get('$ref').toString().substring(2).split('/')) {
            // ~1 и ~0 это экранированные "/" и "~" по стандарту JSON Pointer
            current = current?.get(part.replace('~1', '/').replace('~0', '~'))
        }
        node = current
    }
    return node
}

// Первое значение, отличное от null (0 и false) - тоже считаются значениями)
@NonCPS
def firstNotNull(List values) {
    for (value in values) {
        if (value != null) {
            return value
        }
    }
    return null
}

// Строит пример значения по схеме: используется для тела запроса
@NonCPS
def sampleFromSchema(schema, spec, int depth) {
    schema = deref(schema, spec)
    if (!(schema instanceof Map) || depth > 6) {
        return null
    }

    def preset = firstNotNull([schema.example, schema.default, schema.enum ? schema.enum[0] : null])
    if (preset != null) {
        return preset
    }

    if (schema.allOf) {
        def merged = [:]
        for (part in schema.allOf) {
            def value = sampleFromSchema(part, spec, depth + 1)
            if (value instanceof Map) {
                merged.putAll(value)
            }
        }
        return merged
    }

    if (schema.oneOf || schema.anyOf) {
        return sampleFromSchema((schema.oneOf ?: schema.anyOf)[0], spec, depth + 1)
    }
    def type = schema.type instanceof List ? schema.type.find { it != 'null' } : schema.type
    
    if (type == 'object' || schema.properties) {
        def object = [:]
        for (property in (schema.properties ?: [:]).entrySet()) {
            if (!deref(property.value, spec)?.readOnly) {
                object[property.key] = sampleFromSchema(property.value, spec, depth + 1)
            }
        }
        return object
    }

    if (type == 'array') {
        def item = sampleFromSchema(schema.items, spec, depth + 1)
        return item == null ? [] : [item]
    }

    if (type == 'integer' || type == 'number') {
        return 0
    }

    if (type == 'boolean') {
        return false
    }

    if (type == 'string') {
        def formats = [
            'date'     : '2026-01-01',
            'date-time': '2026-01-01T00:00:00Z',
            'uuid'     : '00000000-0000-0000-0000-000000000000',
            'email'    : 'user@example.com'
        ]
        return formats[schema.format] ?: 'string'
    }

    return null
}

// Значение параметра (path, query, header, formData), если оно задано в спеке
@NonCPS
def parameterValue(parameter, spec) {
    def schema = deref(parameter.schema, spec) ?: parameter
    def fromExamples = null
    if (parameter.examples instanceof Map && parameter.examples) {
        fromExamples = deref(parameter.examples.values().iterator().next(), spec)?.value
    }
    def value = firstNotNull([
        parameter.example,
        parameter.get('x-example'),
        fromExamples,
        schema.example,
        schema.default,
        schema.enum ? schema.enum[0] : null
    ])
    return value instanceof List ? value.join(',') : value
}

// Преобразует значение в текст для поля интерфейса
@NonCPS
def toPrettyText(value) {
    if (value == null) {
        return ''
    }
    if (value instanceof String) {
        return value
    }
    return JsonOutput.prettyPrint(JsonOutput.toJson(value))
}

// Абсолютный базовый URL из спеки (используется, когда параметр baseUrl пуст)
@NonCPS
def baseUrlFromSpec(spec) {
    // OpenAPI 3
    if (spec.servers) {
        def url = spec.servers[0].url?.toString() ?: ''
        for (variable in (spec.servers[0].variables ?: [:]).entrySet()) {
            url = url.replace('{' + variable.key + '}', variable.value.default.toString())
        }
        return url.startsWith('http') ? url : ''
    }
    // Swagger 2
    if (spec.host) {
        def scheme = (!spec.schemes || spec.schemes.contains('https')) ? 'https' : spec.schemes[0]
        return "${scheme}://${spec.host}${spec.basePath ?: ''}".toString()
    }
    return ''
}

// Параметры операции - уровень метода перекрывает уровень пути
@NonCPS
def collectParameters(pathItem, operation, spec) {
    def merged = [:]
    for (raw in ((pathItem.parameters ?: []) + (operation.parameters ?: []))) {
        def parameter = deref(raw, spec)
        if (parameter) {
            merged["${parameter.get('in')}:${parameter.name}".toString()] = parameter
        }
    }
    return merged.values() as List
}

// Формирует комментарий в формате "# имя: описание (варианты)" над параметром в поле urlParams
@NonCPS
def parameterComment(parameter, spec) {
    def schema = deref(parameter.schema, spec) ?: parameter
    def options = schema.enum ?: deref(schema.items, spec)?.enum
    def text = (parameter.description ?: schema.description ?: '').toString().replaceAll(/\s+/, ' ').trim()
    if (options) {
        text = "${text} (${options.join(' | ')})".trim()
    }
    return text ? "# ${parameter.name}: ${text}".toString() : null
}

// Текст поля urlParams (строки key=value)
@NonCPS
def buildUrlParams(String path, List parameters, spec) {
    def lines = []
    // Параметры пути берем из самого URL: /status/{codes}
    for (placeholder in path.findAll(/\{[^}]+\}/)) {
        def name = placeholder.substring(1, placeholder.length() - 1)
        def parameter = parameters.find { it.get('in') == 'path' && it.name == name }
        def value = parameter ? parameterValue(parameter, spec) : null
        def comment = parameter ? parameterComment(parameter, spec) : null
        if (comment) {
            lines << comment
        }
        lines << "${name}=${value != null ? value : '<' + name + '>'}".toString()
    }
    // Обязательные query активны, необязательные закомментированы символом #
    for (parameter in parameters.findAll { it.get('in') == 'query' }) {
        def comment = parameterComment(parameter, spec)
        if (comment) {
            lines << comment
        }
        def value = parameterValue(parameter, spec)
        def line = "${parameter.name}=${value != null ? value : '<' + parameter.name + '>'}".toString()
        lines << (parameter.required ? line : '# ' + line)
    }
    return lines
}

// Тело запроса и его Content-Type (OpenAPI 3, Swagger 2 body, Swagger 2 formData)
@NonCPS
def buildBody(operation, List parameters, spec) {
    def requestBody = deref(operation.requestBody, spec)
    def bodyParameter = parameters.find { it.get('in') == 'body' }
    def formParameters = parameters.findAll { it.get('in') == 'formData' }
    def consumes = operation.consumes ?: spec.consumes
    def notes = []
    // OpenAPI 3
    if (requestBody?.content) {
        def types = requestBody.content.keySet() as List
        def contentType = types.find { it.contains('json') } ?:
            types.find { it == 'application/x-www-form-urlencoded' } ?:
            types.find { it == 'multipart/form-data' } ?:
            types[0]
        def media = requestBody.content[contentType]
        def fromExamples = null
        if (media.examples) {
            fromExamples = deref(media.examples.values().iterator().next(), spec)?.value
        }
        def sample = firstNotNull([media.example, fromExamples, sampleFromSchema(media.schema, spec, 0)])
        return [contentType: contentType, text: toPrettyText(sample), notes: notes]
    }
    // Swagger 2 - тело целиком
    if (bodyParameter) {
        def contentType = consumes ? (consumes.find { it.contains('json') } ?: consumes[0]) : 'application/json'
        def sample = sampleFromSchema(bodyParameter.schema, spec, 0)
        return [contentType: contentType, text: toPrettyText(sample), notes: notes]
    }
    // Swagger 2 - поля формы, редактируются как JSON-объект
    if (formParameters) {
        def multipart = consumes?.contains('multipart/form-data') || formParameters.any { it.type == 'file' }
        def form = [:]
        for (parameter in formParameters) {
            if (parameter.type == 'file') {
                notes << "file upload is not supported: ${parameter.name}".toString()
                continue
            }
            def value = parameterValue(parameter, spec)
            form[parameter.name] = value != null ? value : 'string'
        }
        def contentType = multipart ? 'multipart/form-data' : 'application/x-www-form-urlencoded'
        return [contentType: contentType, text: toPrettyText(form), notes: notes]
    }
    return [contentType: null, text: '', notes: notes]
}

// Добавляет заголовки (или query-параметр) авторизации по securityDefinitions / securitySchemes
@NonCPS
def addSecurity(operation, spec, Map headers, List urlLines) {
    // security: [] у операции означает "без авторизации", даже если есть глобальная
    def security = operation.containsKey('security') ? operation.security : spec.security
    if (!security) {
        return
    }
    def schemes = spec.components?.securitySchemes ?: spec.securityDefinitions ?: [:]
    for (name in security[0].keySet()) {
        def scheme = schemes[name]
        if (!scheme) {
            continue
        }
        def isBasic = scheme.type == 'basic' ||
            (scheme.type == 'http' && scheme.scheme?.toString()?.toLowerCase() == 'basic')
        if (isBasic) {
            headers['Authorization'] = 'Basic <base64 login:password>'
        } else if (scheme.type in ['http', 'oauth2', 'openIdConnect']) {
            headers['Authorization'] = 'Bearer <token>'
        } else if (scheme.type == 'apiKey') {
            if (scheme.get('in') == 'header') {
                headers[scheme.name] = '<api-key>'
            } else if (scheme.get('in') == 'query') {
                urlLines << "${scheme.name}=<api-key>".toString()
            } else {
                headers['Cookie'] = "${scheme.name}=<api-key>".toString()
            }
        }
    }
}

// Одна операция (путь + метод) - тексты для всех полей интерфейса
@NonCPS
def buildOperation(String path, pathItem, operation, spec) {
    def parameters = collectParameters(pathItem, operation, spec)
    def urlLines = buildUrlParams(path, parameters, spec)
    def headers = [:]
    // Заголовки из параметров. Без значения ставим <имя>: такой заголовок не отправляется
    for (parameter in parameters.findAll { it.get('in') == 'header' }) {
        def value = parameterValue(parameter, spec)
        headers[parameter.name] = value != null ? value.toString() : "<${parameter.name}>".toString()
    }
    // Accept: из produces (Swagger 2) или из успешного ответа (OpenAPI 3)
    def produces = operation.produces ?: spec.produces
    if (!produces) {
        def success = operation.responses?.find { it.key.toString().startsWith('2') }
        produces = success ? deref(success.value, spec)?.content?.keySet() as List : null
    }
    if (produces) {
        headers['Accept'] = produces.contains('application/json') ? 'application/json' : produces[0]
    }
    addSecurity(operation, spec, headers, urlLines)
    def body = buildBody(operation, parameters, spec)
    if (body.contentType) {
        headers['Content-Type'] = body.contentType
    }
    return [
        summary: (operation.summary ?: operation.operationId ?: '').toString().trim(),
        description: (operation.description ?: '').toString().trim(),
        notes  : body.notes.join('; '),
        params : urlLines.join('\n'),
        headers: headers ? toPrettyText(headers) : '{}',
        body   : body.text
    ]
}

// Сборка спецификации в формате Base64(JSON) вида { base, ops: { путь: { МЕТОД: {...} } } }
// Хранится в скрытом параметре swaggerData
@NonCPS
def buildSwaggerData(spec) {
    def operations = [:]
    for (pathEntry in (spec?.paths ?: [:]).entrySet()) {
        def path = pathEntry.key.toString()
        def pathItem = deref(pathEntry.value, spec)
        def methods = [:]
        for (method in HTTP_METHODS) {
            def operation = pathItem?.get(method.toLowerCase())
            if (operation != null) {
                methods[method] = buildOperation(path, pathItem, operation, spec)
            }
        }
        if (methods) {
            operations[path] = methods
        }
    }
    if (!operations) {
        return ''
    }
    def json = JsonOutput.toJson([base: baseUrlFromSpec(spec), ops: operations])
    // Длина, кратная 3, дает Base64 без "=": этот символ мешает передаче между параметрами
    while (json.getBytes('UTF-8').length % 3 != 0) {
        json += ' '
    }
    return json.getBytes('UTF-8').encodeBase64().toString()
}

// Интерфейс (плагин Active Choices)

// Обертка для скрипта параметра: всегда в sandbox, с запасным вариантом при ошибке
def groovyScript(String code, String fallback) {
    return [
        $class        : 'GroovyScript',
        script        : [$class: 'SecureGroovyScript', sandbox: true, script: code],
        fallbackScript: [$class: 'SecureGroovyScript', sandbox: true, script: fallback]
    ]
}

// Выпадающий список, зависящий от других параметров
def cascadeChoice(String name, String description, String references, String code, boolean filterable) {
    return [
        $class              : 'CascadeChoiceParameter',
        choiceType          : 'PT_SINGLE_SELECT',
        name                : name,
        description         : description,
        referencedParameters: references,
        filterable          : filterable,
        script              : groovyScript(code, "return ['Script error, check the Jenkins log']")
    ]
}

// HTML-блок. choiceType: ET_FORMATTED_HTML (видимый) или ET_FORMATTED_HIDDEN_HTML (скрытый)
def htmlReference(String name, String description, String references, String code, String choiceType) {
    return [
        $class              : 'DynamicReferenceParameter',
        choiceType          : choiceType,
        omitValueField      : true,
        name                : name,
        description         : description,
        referencedParameters: references,
        script              : groovyScript(code, "return 'Script error, check the Jenkins log'")
    ]
}

// Объявляет все параметры джобы
def applyJobParameters(String swaggerData) {
    def common = '''
        import groovy.json.JsonSlurperClassic

        def decode = { s -> (s ?: '').toString().replaceAll(/&#(\\d+);/) { all, code -> ((code as int) as char).toString() } }
        def raw = ''
        def endpointValue = ''
        def methodValue = ''

        try { raw = swaggerData?.toString()?.tokenize(',')?.find { it } ?: '' } catch (e) {}
        try { endpointValue = decode(endpoint).trim() } catch (e) {}
        try { methodValue = method?.toString()?.trim() ?: '' } catch (e) {}

        def data = raw ? new JsonSlurperClassic().parseText(new String(raw.decodeBase64(), 'UTF-8')) : [:]
        def operations = data.ops ?: [:]
        def methods = operations[endpointValue] ?: [:]
        def available = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'].findAll { methods[it] }

        if (!methods[methodValue] && available) {
            methodValue = available[0]
        }

        def operation = methods[methodValue]
        def escape = { s -> (s ?: '').toString().replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;') }
        def textArea = { s, rows -> "<textarea name='value' rows='" + rows + "' cols='90'>" + escape(s) + "</textarea>" }
    '''.stripIndent()

    def endpointScript = common + '''
        return operations ? operations.keySet().sort() : ['Run the job with updateParams enabled first']
    '''.stripIndent()

    def methodScript = common + '''
        return available ?: ['-']
    '''.stripIndent()

    def infoScript = common + '''
        if (!operation) {
            return '<i>No data</i>'
        }

        def html = '<b>' + escape(methodValue) + ' ' + escape(endpointValue) + '</b>'

        if (operation.summary) {
            html += ': ' + escape(operation.summary)
        }
        if (operation.description && operation.description != operation.summary) {
            html += '<br>' + escape(operation.description).replace('\\n', '<br>')
        }

        if (operation.notes) {
            html += '<br><i>' + escape(operation.notes) + '</i>'
        }

        return html
    '''.stripIndent()

    def urlParamsScript = common + "return textArea(operation?.params, 6)\n"
    def headersScript   = common + "return textArea(operation?.headers, 6)\n"
    def bodyScript      = common + "return textArea(operation?.body, 12)\n"

    // Скрытое поле с разобранной спекой, от него зависят все остальные
    def dataScript = "return \"<input type='hidden' name='value' value='${swaggerData}'>\""

    def dependsOnSelection = 'swaggerData,endpoint,method'

    properties([
        parameters([
            booleanParam(
                name: 'updateParams',
                defaultValue: false,
                description: 'Update the Swagger file from the repository (no request is sent)'
            ),
            string(
                name: 'swaggerRepo',
                defaultValue: params.swaggerRepo ?: DEFAULT_REPO,
                description: 'Git repository with the Swagger file for updating parameters'
            ),
            string(
                name: 'swaggerBranch',
                defaultValue: params.swaggerBranch ?: DEFAULT_BRANCH,
                description: 'Git branch'
            ),
            string(
                name: 'swaggerFile',
                defaultValue: params.swaggerFile ?: DEFAULT_FILE,
                description: 'Path to the Swagger or OpenAPI file in the repository (supports JSON and YAML formats)'
            ),
            string(
                name: 'baseUrl',
                defaultValue: params.baseUrl == null ? DEFAULT_BASE_URL : params.baseUrl,
                description: 'Base URL including basePath (leave empty to use the one from the Swagger spec)'
            ),
            // Скрытый параметр с содержимым Swagger спеки
            htmlReference(
                'swaggerData',
                '',
                '',
                dataScript,
                'ET_FORMATTED_HIDDEN_HTML'
            ),
            cascadeChoice(
                'endpoint',
                'Endpoint',
                'swaggerData',
                endpointScript,
                true
            ),
            cascadeChoice(
                'method',
                'Available HTTP methods',
                'swaggerData,endpoint',
                methodScript,
                false
            ),
            htmlReference(
                'endpointInfo',
                'Summary and description of the method for the endpoint',
                dependsOnSelection,
                infoScript,
                'ET_FORMATTED_HTML'
            ),
            htmlReference(
                'urlParams',
                'Path and query parameters (key=value, lines starting with # are ignored)',
                dependsOnSelection,
                urlParamsScript,
                'ET_FORMATTED_HTML'
            ),
            htmlReference(
                'headers',
                'Request headers (JSON)',
                dependsOnSelection,
                headersScript,
                'ET_FORMATTED_HTML'
            ),
            htmlReference(
                'body',
                'Request body (not sent with GET)',
                dependsOnSelection,
                bodyScript,
                'ET_FORMATTED_HTML'
            )
        ])
    ])
}

// Сборка запроса

@NonCPS
def urlEncode(String value) {
    return URLEncoder.encode(value, 'UTF-8').replace('+', '%20')
}

@NonCPS
def shellQuote(String value) {
    if (value.contains('\n') || value.contains('\r') || value.contains('\t')) {
        def escaped = value
            .replace('\\', '\\\\')
            .replace("'", "\\'")
            .replace('\n', '\\n')
            .replace('\r', '\\r')
            .replace('\t', '\\t')
        return "\$'" + escaped + "'"
    }
    return "'" + value.replace("'", "'\\''") + "'"
}

@NonCPS
def parseJsonObject(String text) {
    try {
        def result = new JsonSlurperClassic().parseText(text)
        return result instanceof Map ? result : null
    } catch (Exception e) {
        return null
    }
}

@NonCPS
def buildRequest(Map input, String userId) {
    // 1. Путь и query
    def path = input.endpoint.replaceAll(/&#(\d+);/) { all, code -> ((code as int) as char).toString() }
    def query = []
    for (line in (input.urlParams ?: '').split('\n')) {
        def clean = line.trim()
        if (!clean || clean.startsWith('#') || !clean.contains('=')) {
            continue
        }
        def pair = clean.split('=', 2)
        def key = pair[0].trim()
        def value = pair[1].trim()
        if (value.startsWith('<') && value.endsWith('>')) {
            return [error: "Fill in the parameter '${key}' or comment the line out with #".toString()]
        }
        if (path.contains('{' + key + '}')) {
            path = path.replace('{' + key + '}', urlEncode(value))
        } else {
            query << urlEncode(key) + '=' + urlEncode(value)
        }
    }
    if (path.contains('{')) {
        return [error: "Path parameters are not filled in: ${path}".toString()]
    }
    // 2. Базовый URL: из параметра или из спеки по умолчанию
    def base = input.baseUrl?.trim()
    if (!base && input.swaggerData) {
        base = parseJsonObject(new String(input.swaggerData.decodeBase64(), 'UTF-8'))?.base
    }
    if (!base) {
        return [error: 'Set baseUrl: the spec has no absolute server URL']
    }
    def url = base.replaceAll('/+$', '') + path
    if (query) {
        url += '?' + query.join('&')
    }
    // 3. Заголовки
    def headers = input.headers?.trim() ? parseJsonObject(input.headers) : [:]
    if (headers == null) {
        return [error: 'The headers field must be a JSON object']
    }
    def body = input.method == 'GET' ? '' : (input.body ?: '').trim()
    def contentType = headers.find { it.key.equalsIgnoreCase('Content-Type') }?.value?.toString() ?: ''
    def isMultipart = contentType.startsWith('multipart/')
    def isForm = isMultipart || contentType.startsWith('application/x-www-form-urlencoded')
    // -g отключает раскрытие {} и [] в URL + таймаут от зависания
    def args = [
        '-sS', '-g',
        '--connect-timeout 10', '--max-time 300',
        '-X ' + input.method,
        shellQuote(url),
        '-H ' + shellQuote('jenkinsUser: ' + userId)
    ]
    def warnings = []
    for (header in headers.entrySet()) {
        def value = header.value == null ? '' : header.value.toString()
        if (value =~ /<[^>]+>/) {
            warnings << "Header '${header.key}' is not filled in and was skipped".toString()
            continue
        }
        if (isMultipart && header.key.equalsIgnoreCase('Content-Type')) {
            continue
        }
        def line = "${header.key}: ${value}".toString().replaceAll('[\r\n]+', ' ')
        args << '-H ' + shellQuote(line)
    }
    // 4. Тело (поля формы или текст как есть)
    if (body && isForm) {
        def fields = parseJsonObject(body)
        if (fields == null) {
            return [error: 'The body of a form request must be a JSON object']
        }
        for (field in fields.entrySet()) {
            for (value in (field.value instanceof List ? field.value : [field.value])) {
                if (isMultipart) {
                    args << '--form-string ' + shellQuote("${field.key}=${value}".toString())
                } else {
                    args << '--data ' + shellQuote(urlEncode(field.key.toString()) + '=' + urlEncode(value.toString()))
                }
            }
        }
    } else if (body) {
        if (!contentType) {
            args << '-H ' + shellQuote('Content-Type: application/json')
        }
        args << '--data-raw ' + shellQuote(body)
    }

    return [url: url, args: args.join(' '), warnings: warnings]
}

// Цветной вывод в лог (плагин AnsiColor)
// Коды: 32 зеленый, 33 желтый, 34 синий
def printColor(String code, String text) {
    echo "\u001B[${code}m${text}\u001B[0m"
}

// Логин запустившего сборку (для запусков по расписанию и т.п. вернет "jenkins")
def buildUserId() {
    def causes = currentBuild.getBuildCauses('hudson.model.Cause$UserIdCause')
    return causes ? causes[0].userId : 'jenkins'
}

// Этап "Update Swagger Params" - клонирование репозитория, разбор спеки и обновление параметров
def updateSwaggerParameters() {
    def repo = params.swaggerRepo ?: DEFAULT_REPO
    def branch = params.swaggerBranch ?: DEFAULT_BRANCH
    def file = params.swaggerFile ?: DEFAULT_FILE
    printColor('34', "Cloning repository: ${repo} (branch: ${branch})")
    checkout([
        $class           : 'GitSCM',
        branches         : [[name: "*/${branch}"]],
        userRemoteConfigs: [[url: repo]]
    ])
    if (!fileExists(file)) {
        error "File not found in the repository: ${file}"
    }
    // readYaml читает YAML и JSON
    def swaggerData = buildSwaggerData(readYaml(file: file))
    if (!swaggerData) {
        error "No endpoints found in ${file}"
    }
    applyJobParameters(swaggerData)
    currentBuild.displayName = "#${env.BUILD_NUMBER} Update swagger params"
    printColor('32', "Job parameters updated from ${file} (${swaggerData.length()} characters)")
}

// Этап "API request": проверка выбора, сборка и выполнение curl, вывод ответа
def sendApiRequest() {
    if (!params.endpoint?.startsWith('/') || !(params.method in HTTP_METHODS)) {
        error 'Endpoint or method is not selected. Run the job with updateParams enabled first.'
    }
    def input = [
        endpoint : params.endpoint,
        method   : params.method,
        urlParams: params.urlParams,
        headers  : params.headers,
        body     : params.body,
        baseUrl  : params.baseUrl,
        // Значение HTML-параметра может прийти с запятой на конце
        swaggerData: params.swaggerData?.tokenize(',')?.find { it }
    ]
    def request = buildRequest(input, buildUserId())
    if (request.error) {
        error request.error
    }
    for (warning in request.warnings) {
        printColor('33', warning)
    }
    printColor('34', "Target URL: ${params.method} ${request.url}")
    // -i добавляет заголовки ответа при ручном повторе
    echo 'Command to reproduce the request:'
    echo "curl -i ${request.args}"
    // Команда пишется в файл: так ее не нужно повторно экранировать для sh
    writeFile(
        file: 'request.sh',
        text: "curl ${request.args} -o response.txt -w '%{http_code}'\n",
        encoding: 'UTF-8'
    )
    // "#!/bin/sh" отключает трассировку команд в логе.
    // "|| true": при сетевой ошибке curl вернет код 000, обработаем его ниже
    def code = sh(script: '#!/bin/sh\nbash request.sh || true', returnStdout: true).trim()
    currentBuild.description = "${params.method} ${request.url}"
    currentBuild.displayName = "#${env.BUILD_NUMBER} ${code.startsWith('2') ? '✅' : '⚠'} ${code}"
    if (code == '000') {
        error 'The request failed: no HTTP response (see the curl message above)'
    }
    def response = fileExists('response.txt') ? readFile(file: 'response.txt', encoding: 'UTF-8') : ''
    try {
        response = writeJSON(json: readJSON(text: response), returnText: true, pretty: 4)
    } catch (Exception e) {
        // Ответ не JSON: выводим как есть
    }
    printColor(code.startsWith('2') ? '32' : '33', "Response code: ${code}\n${response}")
}

// Pipeline

// Если первый запуск новой джобы, то параметров еще нет, значит объявляем пустые
if (!params.containsKey('swaggerFile')) {
    applyJobParameters('')
}

pipeline {
    agent {
        label 'linux'
    }
    options {
        ansiColor('xterm')
        timestamps()
        timeout(time: 10, unit: 'MINUTES')
        // Репозиторий клонируется только на этапе обновления
        skipDefaultCheckout(true)
    }

    stages {
        stage('Update Swagger Params') {
            when {
                expression { params.updateParams == true }
            }
            steps {
                script {
                    updateSwaggerParameters()
                }
            }
        }
        stage('API request') {
            when {
                expression { params.updateParams != true }
            }
            steps {
                script {
                    sendApiRequest()
                }
            }
        }
    }
    post {
        always {
            cleanWs()
        }
    }
}
