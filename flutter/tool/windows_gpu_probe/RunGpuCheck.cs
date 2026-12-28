// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Management;
using System.Text;
using System.Threading;

// Windows .NET Framework 4.x, no admin privileges or network required.
class RunGpuCheck {
    static StreamWriter output;
    static void Log(string text) {
        Console.WriteLine(text);
        output.WriteLine(text);
    }

    static bool Run(string mode, bool comparison = false, bool copy = false) {
        // Compare the same native target. The override only affects this
        // diagnostic child process, never the installed player or user prefs.
        int expected = comparison ? 1 : 3;
        Log("Testing " + mode + (copy ? " (copy)" : "") + (comparison ? " | fullscreen" : " | 1280x720 and fullscreen"));
        File.WriteAllText("run.txt", "");
        var counters = new Dictionary<string, PerformanceCounter>();
        var samples = new List<Tuple<DateTime, string, double>>();
        var launch = new ProcessStartInfo("marco_movie.exe", mode + " --native" + (comparison ? " 0" : " 1280 0 1280")) {
            UseShellExecute = false, CreateNoWindow = true
        };
        launch.EnvironmentVariables.Remove("MARCOMOVIE_MPV_COPY");
        if (copy) launch.EnvironmentVariables["MARCOMOVIE_MPV_COPY"] = "1";
        using (var p = Process.Start(launch)) {
            var timer = Stopwatch.StartNew();
            try {
                if (!p.WaitForExit(1250)) {
                    string prefix = "pid_" + p.Id + "_";
                    var category = new PerformanceCounterCategory("GPU Engine");
                    foreach (var id in category.GetInstanceNames().Where(s => s.StartsWith(prefix))) {
                        var c = new PerformanceCounter("GPU Engine", "Utilization Percentage", id, true);
                        counters.Add(id.Substring(prefix.Length), c);
                        c.NextValue();
                    }
                    while (!p.WaitForExit(350) && timer.Elapsed.TotalSeconds < 45) {
                        foreach (var pair in counters) {
                            try {
                                var reading = pair.Value.NextValue();
                                samples.Add(Tuple.Create(DateTime.Now, pair.Key, (double)reading));
                            } catch (InvalidOperationException) { }
                        }
                    }
                }
            } catch (Exception ex) {
                Log("GPU counters unavailable: " + ex.GetType().Name);
            } finally {
                foreach (var c in counters.Values) c.Dispose();
                if (!p.WaitForExit(Math.Max(0, 45000 - (int)timer.ElapsedMilliseconds))) {
                    Log("Playback timed out");
                    p.Kill();
                    p.WaitForExit();
                }
            }
            Log("Player exit code " + p.ExitCode + " (0x" + p.ExitCode.ToString("X8") + ")");
            int phases = 0;
            int frames = 0;
            bool finished = false, failed = false;
            DateTime begin = DateTime.MinValue;
            foreach (string line in File.ReadAllLines("run.txt")) {
                Log(line);
                if (line.EndsWith(" done")) finished = true;
                if (line.Contains(" stalled ") || line.Contains(" player error") ||
                        line.Contains(" ERROR ")) failed = true;
                if (line.Contains(" frames ")) frames++;
                if (line.Contains(" BEGIN ")) begin = DateTime.Parse(line.Split(' ')[0], CultureInfo.InvariantCulture);
                if (!line.Contains(" END ") || begin == DateTime.MinValue) continue;
                var end = DateTime.Parse(line.Split(' ')[0], CultureInfo.InvariantCulture);
                // Discard the first interval straddling the warm-up boundary.
                var rows = samples.Where(v => v.Item1 > begin && v.Item1 < end)
                    .GroupBy(v => v.Item2).Select(g => new {
                        Id = g.Key, Values = g.Skip(1).Select(v => v.Item3).ToArray()
                    }).Where(g => g.Values.Length >= 3).ToList();
                foreach (var row in rows.Where(g => g.Values.Max() > 0 ||
                        g.Id.EndsWith("_3D") || g.Id.EndsWith("_VideoDecode"))) {
                    Log(string.Format("{0}  avg {1:F2}%  max {2:F2}%  n={3}",
                        row.Id, row.Values.Average(), row.Values.Max(), row.Values.Length));
                }
                if (rows.Count == 0) Log("No usable GPU samples");
                else if (line.Contains("playing=true") && line.Contains("outputReady=true")
                        && line.Contains("source=3840x2160")) phases++;
                begin = DateTime.MinValue;
            }
            return phases == expected && frames == expected && finished && !failed && p.ExitCode == 0;
        }
    }

    static int Main() {
        Directory.SetCurrentDirectory(AppDomain.CurrentDomain.BaseDirectory);
        Thread.CurrentThread.CurrentCulture = CultureInfo.InvariantCulture;
        using (output = new StreamWriter("GPU-report.txt", false, Encoding.UTF8)) {
            output.AutoFlush = true;
            Log("Marco Movie | HEVC Main10 SDR 3840x2160 60 fps | per-process GPU engines");
            try {
                using (var query = new ManagementObjectSearcher("SELECT Name,DriverVersion FROM Win32_VideoController")) {
                    foreach (var gpu in query.Get()) Log(gpu["Name"] + " | " + gpu["DriverVersion"]);
                }
            } catch (Exception) { Log("Adapter information unavailable"); }
            bool complete = true;
            foreach (var mode in new [] {"mdk", "mpv"}) {
                try {
                    complete &= Run(mode);
                    var lines = File.ReadAllLines("run.txt");
                    if (mode == "mpv" && lines.Any(s => s.Contains(" END 0 ") &&
                            s.Contains("target=3840.0x2160.0"))) {
                        complete &= Run(mode, true, true);
                        complete &= Run(mode, true);
                    }
                }
                catch (Exception ex) { Log("Failed: " + ex.GetType().Name); complete = false; }
            }
            Log(complete ? "Report saved to GPU-report.txt" : "Incomplete run, see GPU-report.txt");
            return complete ? 0 : 1;
        }
    }
}
