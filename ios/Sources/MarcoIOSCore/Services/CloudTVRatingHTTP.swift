// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private final class RatingTransport: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForResource = 10
        config.httpMaximumConnectionsPerHost = 3
        return URLSession(configuration: config, delegate: RatingTransport(), delegateQueue: nil)
    }()

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    static func data(_ request: URLRequest) async -> Data? {
        guard request.url?.scheme == "https",
              let (data, response) = try? await session.marcoData(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return data
    }
}

extension CloudTVRatingService {
    public static let shared = CloudTVRatingService(snapshot: {
        let (revision, profile) = CloudTVScope.shared.ratingSnapshot
        return (revision, IOSStorageManager.shared.isPrivateSpaceActive ? nil : profile)
    }, load: { await RatingTransport.data($0) })
}
