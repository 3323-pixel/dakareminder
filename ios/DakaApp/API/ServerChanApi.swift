import Foundation

/// Server酱推送 API（1:1 复刻 Android ServerChanApi）
/// 文档: https://sct.ftqq.com/
enum ServerChanApi {
    enum ApiError: LocalizedError {
        case emptySendKey
        case invalidURL
        case httpError(code: Int, body: String)

        var errorDescription: String? {
            switch self {
            case .emptySendKey:
                return "SendKey 不能为空"
            case .invalidURL:
                return "无效的请求地址"
            case let .httpError(code, body):
                return "Server酱推送失败: \(code) \(body)"
            }
        }
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 15
        return URLSession(configuration: config)
    }()

    static func send(sendKey: String, title: String, desp: String = "") async -> Result<Void, Error> {
        let trimmedKey = sendKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedKey.isEmpty {
            return .failure(ApiError.emptySendKey)
        }

        guard var components = URLComponents(string: "https://sctapi.ftqq.com/\(trimmedKey).send") else {
            return .failure(ApiError.invalidURL)
        }
        components.queryItems = [
            URLQueryItem(name: "title", value: String(title.prefix(32))),
            URLQueryItem(name: "desp", value: desp)
        ]
        guard let url = components.url else {
            return .failure(ApiError.invalidURL)
        }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"

        do {
            let (data, response) = try await session.data(for: request)
            let body = String(data: data, encoding: .utf8) ?? ""
            let statusCode = (response as? HTTPURLResponse)?.statusCode ?? 0
            if (200...299).contains(statusCode) {
                return .success(())
            } else {
                return .failure(ApiError.httpError(code: statusCode, body: body))
            }
        } catch {
            return .failure(error)
        }
    }
}
