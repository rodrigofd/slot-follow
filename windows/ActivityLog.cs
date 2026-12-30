using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;

namespace SlotFollow;

/// <summary>The log shown in the window and added to reports. Kept in a file, so it survives restarts.</summary>
internal static class ActivityLog
{
  private const long MaxBytes = 200_000;
  private static readonly object Gate = new();
  private static readonly string Current = Path.Combine(Settings.Folder, "log.txt");
  private static readonly string Previous = Path.Combine(Settings.Folder, "log.old.txt");

  public static event Action? Changed;

  public static void Add(string message)
  {
    lock (Gate)
    {
      try
      {
        Directory.CreateDirectory(Settings.Folder);
        if (File.Exists(Current) && new FileInfo(Current).Length > MaxBytes)
        {
          File.Move(Current, Previous, true);
        }
        File.AppendAllText(Current, $"{DateTime.Now:MM-dd HH:mm:ss.fff}  {message}\n");
      }
      catch (IOException)
      {
        // A log that cannot be written must not stop the switch it describes.
      }
    }
    Changed?.Invoke();
  }

  /// <summary>The last lines, oldest first.</summary>
  public static IReadOnlyList<string> Tail(int count)
  {
    lock (Gate)
    {
      try
      {
        return new[] { Previous, Current }.Where(File.Exists).SelectMany(File.ReadAllLines).TakeLast(count).ToList();
      }
      catch (IOException error)
      {
        return [$"Cannot read the log: {error.Message}"];
      }
    }
  }
}
