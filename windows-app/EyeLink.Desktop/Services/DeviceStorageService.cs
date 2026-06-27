using EyeLink.Desktop.Models;
using Microsoft.Data.Sqlite;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Threading.Tasks;

namespace EyeLink.Desktop.Services;

/// <summary>
/// Persists paired device records to SQLite.
/// Session tokens are protected with DPAPI (Windows Data Protection API)
/// before storage — never written as plaintext.
/// </summary>
public sealed class DeviceStorageService : IAsyncDisposable
{
    private readonly ILogger<DeviceStorageService> _logger;
    private readonly string _dbPath;
    private SqliteConnection? _connection;

    public DeviceStorageService(ILogger<DeviceStorageService> logger)
    {
        _logger = logger;
        var appData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var dir = Path.Combine(appData, "EyeDispLink");
        Directory.CreateDirectory(dir);
        _dbPath = Path.Combine(dir, "devices.db");
    }

    // ─── Init ────────────────────────────────────────────────────────────────

    private async ValueTask EnsureOpenAsync()
    {
        if (_connection is not null) return;

        _connection = new SqliteConnection($"Data Source={_dbPath}");
        await _connection.OpenAsync();

        await using var cmd = _connection.CreateCommand();
        cmd.CommandText = """
            CREATE TABLE IF NOT EXISTS devices (
                id                TEXT PRIMARY KEY,
                name              TEXT NOT NULL,
                address           TEXT NOT NULL,
                port              INTEGER NOT NULL,
                public_key_b64    TEXT NOT NULL,
                session_token_enc TEXT NOT NULL,   -- DPAPI-encrypted, base64
                session_expires   TEXT NOT NULL,   -- ISO 8601
                last_connected    TEXT NOT NULL,
                is_paired         INTEGER NOT NULL DEFAULT 1
            );
            """;
        await cmd.ExecuteNonQueryAsync();
        _logger.LogDebug("Device storage initialised at {path}", _dbPath);
    }

    // ─── CRUD ────────────────────────────────────────────────────────────────

    public async Task SaveDeviceAsync(Device device)
    {
        await EnsureOpenAsync();
        var encToken = ProtectToken(device.SessionToken);

        await using var cmd = _connection!.CreateCommand();
        cmd.CommandText = """
            INSERT INTO devices
                (id, name, address, port, public_key_b64, session_token_enc, session_expires, last_connected, is_paired)
            VALUES
                ($id, $name, $addr, $port, $pk, $tok, $exp, $lc, $paired)
            ON CONFLICT(id) DO UPDATE SET
                name              = excluded.name,
                address           = excluded.address,
                port              = excluded.port,
                public_key_b64    = excluded.public_key_b64,
                session_token_enc = excluded.session_token_enc,
                session_expires   = excluded.session_expires,
                last_connected    = excluded.last_connected,
                is_paired         = excluded.is_paired;
            """;
        cmd.Parameters.AddWithValue("$id",     device.Id);
        cmd.Parameters.AddWithValue("$name",   device.Name);
        cmd.Parameters.AddWithValue("$addr",   device.Address);
        cmd.Parameters.AddWithValue("$port",   device.Port);
        cmd.Parameters.AddWithValue("$pk",     device.PublicKeyBase64);
        cmd.Parameters.AddWithValue("$tok",    encToken);
        cmd.Parameters.AddWithValue("$exp",    device.SessionExpiresAt.ToString("O"));
        cmd.Parameters.AddWithValue("$lc",     device.LastConnectedAt.ToString("O"));
        cmd.Parameters.AddWithValue("$paired", device.IsPaired ? 1 : 0);

        await cmd.ExecuteNonQueryAsync();
        _logger.LogDebug("Saved device {name}", device.Name);
    }

    public async Task<Device?> GetDeviceAsync(string deviceId)
    {
        await EnsureOpenAsync();
        await using var cmd = _connection!.CreateCommand();
        cmd.CommandText = "SELECT * FROM devices WHERE id = $id";
        cmd.Parameters.AddWithValue("$id", deviceId);

        await using var reader = await cmd.ExecuteReaderAsync();
        if (!await reader.ReadAsync()) return null;

        return ReadDevice(reader);
    }

    public async Task<IReadOnlyList<Device>> GetAllDevicesAsync()
    {
        await EnsureOpenAsync();
        await using var cmd = _connection!.CreateCommand();
        cmd.CommandText = "SELECT * FROM devices WHERE is_paired = 1 ORDER BY last_connected DESC";

        await using var reader = await cmd.ExecuteReaderAsync();
        var devices = new List<Device>();
        while (await reader.ReadAsync())
            devices.Add(ReadDevice(reader));

        return devices;
    }

    public async Task DeleteDeviceAsync(string deviceId)
    {
        await EnsureOpenAsync();
        await using var cmd = _connection!.CreateCommand();
        cmd.CommandText = "DELETE FROM devices WHERE id = $id";
        cmd.Parameters.AddWithValue("$id", deviceId);
        await cmd.ExecuteNonQueryAsync();
        _logger.LogDebug("Deleted device {id}", deviceId);
    }

    public async Task UpdateLastConnectedAsync(string deviceId, DateTimeOffset timestamp)
    {
        await EnsureOpenAsync();
        await using var cmd = _connection!.CreateCommand();
        cmd.CommandText = "UPDATE devices SET last_connected = $lc WHERE id = $id";
        cmd.Parameters.AddWithValue("$id", deviceId);
        cmd.Parameters.AddWithValue("$lc", timestamp.ToString("O"));
        await cmd.ExecuteNonQueryAsync();
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private Device ReadDevice(SqliteDataReader reader)
    {
        var encToken = reader.GetString(reader.GetOrdinal("session_token_enc"));
        var token = UnprotectToken(encToken);

        return new Device(
            Id:               reader.GetString(reader.GetOrdinal("id")),
            Name:             reader.GetString(reader.GetOrdinal("name")),
            Address:          reader.GetString(reader.GetOrdinal("address")),
            Port:             reader.GetInt32(reader.GetOrdinal("port")),
            PublicKeyBase64:  reader.GetString(reader.GetOrdinal("public_key_b64")),
            SessionToken:     token,
            SessionExpiresAt: DateTimeOffset.Parse(reader.GetString(reader.GetOrdinal("session_expires"))),
            LastConnectedAt:  DateTimeOffset.Parse(reader.GetString(reader.GetOrdinal("last_connected"))),
            IsPaired:         reader.GetInt32(reader.GetOrdinal("is_paired")) == 1
        );
    }

    /// <summary>
    /// Encrypts token with DPAPI (user scope — only current Windows user can decrypt).
    /// </summary>
    private static string ProtectToken(string token)
    {
        var plainBytes = Encoding.UTF8.GetBytes(token);
        var encrypted = ProtectedData.Protect(
            plainBytes,
            optionalEntropy: null,
            scope: DataProtectionScope.CurrentUser
        );
        return Convert.ToBase64String(encrypted);
    }

    private static string UnprotectToken(string encBase64)
    {
        var encrypted = Convert.FromBase64String(encBase64);
        var plainBytes = ProtectedData.Unprotect(
            encrypted,
            optionalEntropy: null,
            scope: DataProtectionScope.CurrentUser
        );
        return Encoding.UTF8.GetString(plainBytes);
    }

    public async ValueTask DisposeAsync()
    {
        if (_connection is not null)
        {
            await _connection.CloseAsync();
            _connection.Dispose();
            _connection = null;
        }
    }
}
