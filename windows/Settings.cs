using System;
using System.Collections.Generic;
using System.IO;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.Win32;

namespace SlotFollow;

internal enum Edge
{
  Top,
  Bottom,
  Left,
  Right,
}

/// <summary>The user's choices, in %LocalAppData%\SlotFollow\settings.json.</summary>
internal sealed class Settings
{
  private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
  private const string RunValue = "SlotFollow";

  private static readonly JsonSerializerOptions Format = new()
  {
    WriteIndented = true,
    Converters = { new JsonStringEnumConverter() },
  };

  public static readonly string Folder =
    Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SlotFollow");

  private static readonly string FilePath = Path.Combine(Folder, "settings.json");

  /// <summary>Easy-Switch slot (1 to 3) behind each border. Borders without one are absent.</summary>
  public Dictionary<Edge, int> Edges { get; init; } = [];

  /// <summary>Names of the devices that stay here when the others switch.</summary>
  public HashSet<string> StayBehind { get; init; } = [];

  public bool Paused { get; set; }

  public static Settings Load()
  {
    try
    {
      return JsonSerializer.Deserialize<Settings>(File.ReadAllText(FilePath), Format) ?? new Settings();
    }
    catch (Exception error) when (error is FileNotFoundException or DirectoryNotFoundException)
    {
      return new Settings();
    }
    catch (JsonException error)
    {
      ActivityLog.Add($"Settings file not understood, starting afresh: {error.Message}");
      return new Settings();
    }
  }

  public void Save()
  {
    Directory.CreateDirectory(Folder);
    File.WriteAllText(FilePath, JsonSerializer.Serialize(this, Format));
  }

  public static bool StartsWithWindows
  {
    get
    {
      using RegistryKey? key = Registry.CurrentUser.OpenSubKey(RunKey);
      return key?.GetValue(RunValue) is not null;
    }

    set
    {
      using RegistryKey key = Registry.CurrentUser.CreateSubKey(RunKey);
      if (value)
      {
        key.SetValue(RunValue, $"\"{Environment.ProcessPath}\" {App.BackgroundOption}");
      }
      else
      {
        key.DeleteValue(RunValue, false);
      }
    }
  }
}
