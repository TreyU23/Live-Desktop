import Foundation
import CryptoKit
import Security

// Seals credentials with AES-GCM under a random 256-bit key kept in the user's login Keychain.
// Plaintext/ciphertext travel only on stdin/stdout, never argv, so they stay out of `ps`.
//   live-desktop-credentials protect   < plaintext  > base64(nonce|ciphertext|tag)
//   live-desktop-credentials unprotect < base64     > plaintext

let service = "com.livedesktop.credentials"
let account = "master-key-v1"

func fail(_ code: Int32) -> Never { exit(code) }

func loadKey() -> SymmetricKey? {
    let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: service,
        kSecAttrAccount as String: account,
        kSecReturnData as String: true,
        kSecMatchLimit as String: kSecMatchLimitOne,
    ]
    var item: CFTypeRef?
    guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
          let data = item as? Data, data.count == 32 else { return nil }
    return SymmetricKey(data: data)
}

func createKey() -> SymmetricKey? {
    let key = SymmetricKey(size: .bits256)
    let data = key.withUnsafeBytes { Data($0) }
    let attributes: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: service,
        kSecAttrAccount as String: account,
        kSecValueData as String: data,
        kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
    ]
    let status = SecItemAdd(attributes as CFDictionary, nil)
    if status == errSecDuplicateItem { return loadKey() }  // lost a creation race
    return status == errSecSuccess ? key : nil
}

let args = CommandLine.arguments
guard args.count == 2, ["protect", "unprotect"].contains(args[1]) else { fail(64) }
let input = FileHandle.standardInput.readDataToEndOfFile()
guard input.count <= 1_048_576 else { fail(65) }

do {
    if args[1] == "protect" {
        guard let key = loadKey() ?? createKey() else { fail(70) }
        let sealed = try AES.GCM.seal(input, using: key)
        guard let combined = sealed.combined else { fail(70) }
        FileHandle.standardOutput.write(Data(combined.base64EncodedString().utf8))
    } else {
        guard let text = String(data: input, encoding: .utf8),
              let combined = Data(base64Encoded: text.trimmingCharacters(in: .whitespacesAndNewlines)),
              let key = loadKey() else { fail(65) }
        let plain = try AES.GCM.open(try AES.GCM.SealedBox(combined: combined), using: key)
        FileHandle.standardOutput.write(plain)
    }
} catch {
    fail(1)
}
