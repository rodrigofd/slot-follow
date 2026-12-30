package pro.rodrigofd.slotfollow;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/** The log shown in the app and added to reports. It is kept in a file, so it survives restarts and crashes. */
final class ActivityLog
{
  private static final String TAG = "SlotFollow";
  private static final long MAX_BYTES = 200_000;
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS");

  private static File current;
  private static File previous;
  private static volatile boolean detailed;
  private static volatile int revision;

  private ActivityLog()
  {
  }

  static synchronized void open(Context context)
  {
    if (current != null)
    {
      return;
    }
    current = new File(context.getFilesDir(), "log.txt");
    previous = new File(context.getFilesDir(), "log.old.txt");
    detailed = Settings.isDetailedLog(context);

    Thread.UncaughtExceptionHandler next = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((thread, error) ->
    {
      add("CRASH in " + thread.getName() + "\n" + Log.getStackTraceString(error));
      if (next != null)
      {
        next.uncaughtException(thread, error);
      }
    });
  }

  static synchronized void add(String message)
  {
    Log.i(TAG, message);
    revision++;
    if (current == null)
    {
      return;
    }
    try
    {
      if (current.length() > MAX_BYTES)
      {
        Files.move(current.toPath(), previous.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
      try (PrintWriter writer = new PrintWriter(new FileWriter(current, true)))
      {
        writer.println(LocalDateTime.now().format(TIME) + "  " + message);
      }
    }
    catch (IOException error)
    {
      Log.w(TAG, "Cannot write the log", error);
    }
  }

  /** Raw HID++ traffic. This channel never carries keystrokes. */
  static void packet(String name, String direction, byte[] packet)
  {
    if (!detailed)
    {
      return;
    }
    StringBuilder text = new StringBuilder(name).append(' ').append(direction);
    for (byte value : packet)
    {
      text.append(String.format(" %02X", value));
    }
    add(text.toString());
  }

  static void setDetailed(boolean value)
  {
    detailed = value;
    add("Detailed log " + (value ? "on" : "off"));
  }

  /** Changes whenever a line is added. */
  static int revision()
  {
    return revision;
  }

  /** The last lines, oldest first. */
  static synchronized String tail(int lines)
  {
    StringBuilder text = new StringBuilder();
    try
    {
      for (File file : new File[] {previous, current})
      {
        if (file != null && file.exists())
        {
          text.append(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        }
      }
    }
    catch (IOException error)
    {
      return "Cannot read the log: " + error.getMessage();
    }
    List<String> all = text.toString().lines().collect(Collectors.toList());
    return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
  }
}
