using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

namespace AudioLoopbackHelperApp
{
    internal static class Program
    {
        private const int OUT_SAMPLE_RATE = 48000;
        private const int OUT_CHANNELS = 2;
        private const int OUT_BYTES_PER_FRAME = OUT_CHANNELS * 2; // 16-bit signed LE stereo = 4 bytes/frame

        private const int E_RENDER = 0;
        private const int E_CONSOLE = 0;
        private const int E_MULTIMEDIA = 1;
        private const uint CLSCTX_ALL = 23;
        private const int AUDCLNT_SHAREMODE_SHARED = 0;
        private const uint AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
        private const uint AUDCLNT_BUFFERFLAGS_SILENT = 0x00000002;
        private const int AUDCLNT_E_DEVICE_INVALIDATED = unchecked((int)0x88890004);

        private const ushort WAVE_FORMAT_PCM = 1;
        private const ushort WAVE_FORMAT_IEEE_FLOAT = 3;
        private const ushort WAVE_FORMAT_EXTENSIBLE = 0xFFFE;

        private static readonly Guid IID_IAudioClient = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
        private static readonly Guid IID_IAudioCaptureClient = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");
        private static readonly Guid KSDATAFORMAT_SUBTYPE_PCM = new Guid("00000001-0000-0010-8000-00aa00389b71");
        private static readonly Guid KSDATAFORMAT_SUBTYPE_IEEE_FLOAT = new Guid("00000003-0000-0010-8000-00aa00389b71");

        private const int STD_OUTPUT_HANDLE = -11;

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern IntPtr GetStdHandle(int nStdHandle);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool WriteFile(IntPtr hFile, byte[] lpBuffer, uint nNumberOfBytesToWrite, out uint lpNumberOfBytesWritten, IntPtr lpOverlapped);

        private static bool WriteAllStdout(IntPtr hOut, byte[] buf, int count)
        {
            if (count <= 0) return true;
            if (hOut == IntPtr.Zero || hOut == new IntPtr(-1)) return false;
            int offset = 0;
            while (offset < count)
            {
                uint written;
                byte[] slice;
                if (offset == 0)
                {
                    slice = buf;
                }
                else
                {
                    slice = new byte[count - offset];
                    Buffer.BlockCopy(buf, offset, slice, 0, slice.Length);
                }
                if (!WriteFile(hOut, slice, (uint)(count - offset), out written, IntPtr.Zero))
                {
                    return false;
                }
                if (written == 0)
                {
                    return false;
                }
                offset += (int)written;
            }
            return true;
        }

        private static volatile bool _stopRequested = false;

        [ComImport]
        [Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
        private class MMDeviceEnumeratorComObject
        {
        }

        [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IMMDeviceEnumerator
        {
            [PreserveSig]
            int EnumAudioEndpoints(int dataFlow, int dwStateMask, out IntPtr ppDevices);

            [PreserveSig]
            int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppEndpoint);
        }

        [Guid("D666063F-1587-4E43-81F1-B948E807363F")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IMMDevice
        {
            [PreserveSig]
            int Activate(ref Guid iid, uint dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
        }

        [Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IAudioClient
        {
            [PreserveSig]
            int Initialize(int shareMode, uint streamFlags, long hnsBufferDuration, long hnsPeriodicity, IntPtr pFormat, IntPtr audioSessionGuid);

            [PreserveSig]
            int GetBufferSize(out uint numBufferFrames);

            [PreserveSig]
            int GetStreamLatency(out long phnsLatency);

            [PreserveSig]
            int GetCurrentPadding(out uint numPaddingFrames);

            [PreserveSig]
            int IsFormatSupported(int shareMode, IntPtr pFormat, out IntPtr closestMatch);

            [PreserveSig]
            int GetMixFormat(out IntPtr deviceFormatPointer);

            [PreserveSig]
            int GetDevicePeriod(out long defaultDevicePeriod, out long minimumDevicePeriod);

            [PreserveSig]
            int Start();

            [PreserveSig]
            int Stop();

            [PreserveSig]
            int Reset();

            [PreserveSig]
            int SetEventHandle(IntPtr eventHandle);

            [PreserveSig]
            int GetService(ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppv);
        }

        [Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IAudioCaptureClient
        {
            [PreserveSig]
            int GetBuffer(out IntPtr dataBuffer, out uint numFramesToRead, out uint bufferFlags, out ulong devicePosition, out ulong qpcPosition);

            [PreserveSig]
            int ReleaseBuffer(uint numFramesRead);

            [PreserveSig]
            int GetNextPacketSize(out uint numFramesInNextPacket);
        }

        [StructLayout(LayoutKind.Sequential, Pack = 1)]
        private struct WAVEFORMATEX
        {
            public ushort wFormatTag;
            public ushort nChannels;
            public uint nSamplesPerSec;
            public uint nAvgBytesPerSec;
            public ushort nBlockAlign;
            public ushort wBitsPerSample;
            public ushort cbSize;
        }

        private struct AudioFormatInfo
        {
            public int SampleRate;
            public int Channels;
            public int BitsPerSample;
            public int BlockAlign;
            public bool IsFloat;
            public string FormatName;
        }

        [MTAThread]
        private static int Main(string[] args)
        {
            bool probeOnly = false;
            int durationMs = 0;

            if (args != null)
            {
                for (int i = 0; i < args.Length; i++)
                {
                    string a = (args[i] ?? "").Trim().ToLowerInvariant();
                    if (a == "--probe" || a == "-p")
                    {
                        probeOnly = true;
                    }
                    else if ((a == "--duration" || a == "-d") && i + 1 < args.Length)
                    {
                        int parsed;
                        if (int.TryParse(args[i + 1], out parsed) && parsed > 0)
                        {
                            durationMs = parsed;
                        }
                        i++;
                    }
                }
            }

            Console.CancelKeyPress += delegate(object sender, ConsoleCancelEventArgs e)
            {
                e.Cancel = true;
                _stopRequested = true;
            };

            if (probeOnly)
            {
                return RunProbe();
            }

            return RunLoopbackCapture(durationMs);
        }

        private static bool TryParseMixFormat(IntPtr ptr, out AudioFormatInfo info, out string error)
        {
            info = new AudioFormatInfo();
            error = "";
            if (ptr == IntPtr.Zero)
            {
                error = "null_mix_format";
                return false;
            }

            WAVEFORMATEX wfx = (WAVEFORMATEX)Marshal.PtrToStructure(ptr, typeof(WAVEFORMATEX));
            info.SampleRate = (int)wfx.nSamplesPerSec;
            info.Channels = wfx.nChannels;
            info.BitsPerSample = wfx.wBitsPerSample;
            info.BlockAlign = wfx.nBlockAlign;

            if (info.SampleRate <= 0 || info.Channels <= 0 || info.BitsPerSample <= 0 || info.BlockAlign <= 0)
            {
                error = "invalid_mix_format";
                return false;
            }

            if (wfx.wFormatTag == WAVE_FORMAT_IEEE_FLOAT)
            {
                info.IsFloat = true;
                info.FormatName = "float" + info.BitsPerSample;
                return true;
            }
            if (wfx.wFormatTag == WAVE_FORMAT_PCM)
            {
                info.IsFloat = false;
                info.FormatName = "pcm" + info.BitsPerSample;
                return true;
            }
            if (wfx.wFormatTag == WAVE_FORMAT_EXTENSIBLE && wfx.cbSize >= 22)
            {
                byte[] guidBytes = new byte[16];
                Marshal.Copy(new IntPtr(ptr.ToInt64() + 24), guidBytes, 0, 16);
                Guid subFormat = new Guid(guidBytes);
                if (subFormat == KSDATAFORMAT_SUBTYPE_IEEE_FLOAT)
                {
                    info.IsFloat = true;
                    info.FormatName = "float" + info.BitsPerSample;
                    return true;
                }
                if (subFormat == KSDATAFORMAT_SUBTYPE_PCM)
                {
                    info.IsFloat = false;
                    info.FormatName = "pcm" + info.BitsPerSample;
                    return true;
                }
                error = "unsupported_extensible_subformat_" + subFormat.ToString();
                return false;
            }

            error = "unsupported_format_tag_" + wfx.wFormatTag;
            return false;
        }

        private static bool OpenDefaultLoopbackClient(out IMMDeviceEnumerator enumerator, out IMMDevice device, out IAudioClient audioClient, out IntPtr mixFormatPtr, out AudioFormatInfo fmtInfo, out string error)
        {
            enumerator = null;
            device = null;
            audioClient = null;
            mixFormatPtr = IntPtr.Zero;
            fmtInfo = new AudioFormatInfo();
            error = "";

            try
            {
                enumerator = (IMMDeviceEnumerator)(new MMDeviceEnumeratorComObject());
                int hr = enumerator.GetDefaultAudioEndpoint(E_RENDER, E_MULTIMEDIA, out device);
                if (hr != 0 || device == null)
                {
                    hr = enumerator.GetDefaultAudioEndpoint(E_RENDER, E_CONSOLE, out device);
                }
                if (hr != 0 || device == null)
                {
                    error = "no_default_render_device_hr_0x" + hr.ToString("X8");
                    return false;
                }

                Guid iidClient = IID_IAudioClient;
                object clientObj;
                hr = device.Activate(ref iidClient, CLSCTX_ALL, IntPtr.Zero, out clientObj);
                if (hr != 0 || clientObj == null)
                {
                    error = "activate_audio_client_failed_hr_0x" + hr.ToString("X8");
                    return false;
                }
                audioClient = (IAudioClient)clientObj;

                hr = audioClient.GetMixFormat(out mixFormatPtr);
                if (hr != 0 || mixFormatPtr == IntPtr.Zero)
                {
                    error = "get_mix_format_failed_hr_0x" + hr.ToString("X8");
                    return false;
                }

                if (!TryParseMixFormat(mixFormatPtr, out fmtInfo, out error))
                {
                    return false;
                }

                return true;
            }
            catch (Exception ex)
            {
                error = ex.Message;
                return false;
            }
        }

        private static int RunProbe()
        {
            IMMDeviceEnumerator enumerator = null;
            IMMDevice device = null;
            IAudioClient audioClient = null;
            IntPtr mixFormatPtr = IntPtr.Zero;
            try
            {
                AudioFormatInfo fmtInfo;
                string err;
                if (!OpenDefaultLoopbackClient(out enumerator, out device, out audioClient, out mixFormatPtr, out fmtInfo, out err))
                {
                    WriteProbeJson(false, fmtInfo, err);
                    return 1;
                }

                // Verify loopback initialization succeeds
                long bufferDuration = 2000000; // 200ms in 100ns units
                int hr = audioClient.Initialize(AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, bufferDuration, 0, mixFormatPtr, IntPtr.Zero);
                if (hr != 0)
                {
                    WriteProbeJson(false, fmtInfo, "loopback_init_failed_hr_0x" + hr.ToString("X8"));
                    return 1;
                }

                WriteProbeJson(true, fmtInfo, "");
                return 0;
            }
            catch (Exception ex)
            {
                WriteProbeJson(false, new AudioFormatInfo(), ex.Message);
                return 1;
            }
            finally
            {
                if (mixFormatPtr != IntPtr.Zero) Marshal.FreeCoTaskMem(mixFormatPtr);
                if (audioClient != null) try { Marshal.ReleaseComObject(audioClient); } catch { }
                if (device != null) try { Marshal.ReleaseComObject(device); } catch { }
                if (enumerator != null) try { Marshal.ReleaseComObject(enumerator); } catch { }
            }
        }

        private static void WriteProbeJson(bool ok, AudioFormatInfo fmt, string error)
        {
            string safeErr = (error ?? "").Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\r", " ").Replace("\n", " ");
            string safeFmt = (fmt.FormatName ?? "").Replace("\"", "");
            string json = string.Format(
                "{{\"ok\":{0},\"deviceReady\":{0},\"srcSampleRate\":{1},\"srcChannels\":{2},\"srcBitsPerSample\":{3},\"srcFormat\":\"{4}\",\"outSampleRate\":{5},\"outChannels\":{6},\"outFormat\":\"s16le\",\"error\":\"{7}\"}}",
                ok ? "true" : "false",
                fmt.SampleRate,
                fmt.Channels,
                fmt.BitsPerSample,
                safeFmt,
                OUT_SAMPLE_RATE,
                OUT_CHANNELS,
                safeErr
            );
            byte[] bytes = Encoding.UTF8.GetBytes(json + "\n");
            using (Stream stdout = Console.OpenStandardOutput())
            {
                stdout.Write(bytes, 0, bytes.Length);
                stdout.Flush();
            }
        }

        private static int RunLoopbackCapture(int durationMs)
        {
            IMMDeviceEnumerator enumerator = null;
            IMMDevice device = null;
            IAudioClient audioClient = null;
            IAudioCaptureClient captureClient = null;
            IntPtr mixFormatPtr = IntPtr.Zero;
            bool started = false;

            Action releaseAudioResources = () =>
            {
                if (started && audioClient != null) try { audioClient.Stop(); } catch { }
                started = false;
                if (mixFormatPtr != IntPtr.Zero) { Marshal.FreeCoTaskMem(mixFormatPtr); mixFormatPtr = IntPtr.Zero; }
                if (captureClient != null) { try { Marshal.ReleaseComObject(captureClient); } catch { } captureClient = null; }
                if (audioClient != null) { try { Marshal.ReleaseComObject(audioClient); } catch { } audioClient = null; }
                if (device != null) { try { Marshal.ReleaseComObject(device); } catch { } device = null; }
                if (enumerator != null) { try { Marshal.ReleaseComObject(enumerator); } catch { } enumerator = null; }
            };

            try
            {
                IntPtr hStdOut = GetStdHandle(STD_OUTPUT_HANDLE);
                if (hStdOut == IntPtr.Zero || hStdOut == new IntPtr(-1))
                {
                    Console.Error.WriteLine("[AudioLoopbackHelper] Invalid stdout handle");
                    return 1;
                }

                byte[] rawBuf = new byte[65536];
                float[] stereoL = new float[16384];
                float[] stereoR = new float[16384];
                byte[] outBuf = new byte[65536];
                byte[] silenceChunk = new byte[480 * OUT_BYTES_PER_FRAME]; // 10ms silence chunk (1920 bytes)

                Stopwatch sw = Stopwatch.StartNew();
                long totalFramesWritten = 0;
                long targetTotalFrames = durationMs > 0 ? (long)((durationMs / 1000.0) * OUT_SAMPLE_RATE) : long.MaxValue;
                bool hasInitializedOnce = false;

                Func<bool> emitSilenceForDeficit = () =>
                {
                    long expectedFrames = (long)(sw.Elapsed.TotalSeconds * OUT_SAMPLE_RATE);
                    if (durationMs > 0 && expectedFrames > targetTotalFrames)
                    {
                        expectedFrames = targetTotalFrames;
                    }
                    long deficit = expectedFrames - totalFramesWritten;
                    if (deficit >= 480)
                    {
                        long toWrite = Math.Min(deficit, 4800);
                        while (toWrite > 0 && !_stopRequested)
                        {
                            int chunkFrames = (int)Math.Min(toWrite, 480);
                            if (!WriteAllStdout(hStdOut, silenceChunk, chunkFrames * OUT_BYTES_PER_FRAME))
                            {
                                _stopRequested = true;
                                return false;
                            }
                            totalFramesWritten += chunkFrames;
                            toWrite -= chunkFrames;
                        }
                    }
                    return !_stopRequested;
                };

                int reinitBackoffMs = 100;
                while (!_stopRequested)
                {
                    if (durationMs > 0 && (totalFramesWritten >= targetTotalFrames || sw.ElapsedMilliseconds >= durationMs + 50))
                    {
                        break;
                    }

                    AudioFormatInfo fmtInfo;
                    string err;
                    if (!OpenDefaultLoopbackClient(out enumerator, out device, out audioClient, out mixFormatPtr, out fmtInfo, out err))
                    {
                        releaseAudioResources();
                        if (!hasInitializedOnce)
                        {
                            Console.Error.WriteLine("[AudioLoopbackHelper] " + err);
                            return 1;
                        }
                        if (!emitSilenceForDeficit()) break;
                        Thread.Sleep(reinitBackoffMs);
                        reinitBackoffMs = Math.Min(1000, reinitBackoffMs * 2);
                        continue;
                    }

                    long bufferDuration = 1000000; // 100ms in 100ns units for low latency
                    int hr = audioClient.Initialize(AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, bufferDuration, 0, mixFormatPtr, IntPtr.Zero);
                    if (hr != 0)
                    {
                        releaseAudioResources();
                        if (!hasInitializedOnce)
                        {
                            Console.Error.WriteLine("[AudioLoopbackHelper] Initialize failed hr=0x" + hr.ToString("X8"));
                            return 1;
                        }
                        if (!emitSilenceForDeficit()) break;
                        Thread.Sleep(reinitBackoffMs);
                        reinitBackoffMs = Math.Min(1000, reinitBackoffMs * 2);
                        continue;
                    }

                    Guid iidCapture = IID_IAudioCaptureClient;
                    object capObj;
                    hr = audioClient.GetService(ref iidCapture, out capObj);
                    if (hr != 0 || capObj == null)
                    {
                        releaseAudioResources();
                        if (!hasInitializedOnce)
                        {
                            Console.Error.WriteLine("[AudioLoopbackHelper] GetService(IAudioCaptureClient) failed hr=0x" + hr.ToString("X8"));
                            return 1;
                        }
                        if (!emitSilenceForDeficit()) break;
                        Thread.Sleep(reinitBackoffMs);
                        reinitBackoffMs = Math.Min(1000, reinitBackoffMs * 2);
                        continue;
                    }
                    captureClient = (IAudioCaptureClient)capObj;

                    hr = audioClient.Start();
                    if (hr != 0)
                    {
                        releaseAudioResources();
                        if (!hasInitializedOnce)
                        {
                            Console.Error.WriteLine("[AudioLoopbackHelper] Start failed hr=0x" + hr.ToString("X8"));
                            return 1;
                        }
                        if (!emitSilenceForDeficit()) break;
                        Thread.Sleep(reinitBackoffMs);
                        reinitBackoffMs = Math.Min(1000, reinitBackoffMs * 2);
                        continue;
                    }
                    started = true;
                    hasInitializedOnce = true;
                    reinitBackoffMs = 100;

                    double resampleStep = (double)fmtInfo.SampleRate / (double)OUT_SAMPLE_RATE;
                    double resamplePos = 0.0;
                    float prevL = 0f;
                    float prevR = 0f;
                    bool hasPrev = false;
                    bool needReinit = false;

                    while (!_stopRequested)
                    {
                        if (durationMs > 0 && (totalFramesWritten >= targetTotalFrames || sw.ElapsedMilliseconds >= durationMs + 50))
                        {
                            break;
                        }

                        uint packetFrames = 0;
                        hr = captureClient.GetNextPacketSize(out packetFrames);
                        if (hr != 0)
                        {
                            Console.Error.WriteLine("[AudioLoopbackHelper] GetNextPacketSize hr=0x" + hr.ToString("X8") + ", reinitializing...");
                            needReinit = true;
                            break;
                        }

                        bool gotAnyAudio = false;
                        while (packetFrames > 0 && !_stopRequested)
                        {
                            IntPtr dataPtr;
                            uint numFrames;
                            uint flags;
                            ulong devPos;
                            ulong qpcPos;

                            hr = captureClient.GetBuffer(out dataPtr, out numFrames, out flags, out devPos, out qpcPos);
                            if (hr != 0)
                            {
                                Console.Error.WriteLine("[AudioLoopbackHelper] GetBuffer hr=0x" + hr.ToString("X8") + ", reinitializing...");
                                needReinit = true;
                                break;
                            }

                            try
                            {
                                if (numFrames > 0)
                                {
                                    gotAnyAudio = true;
                                    int nSrc = (int)numFrames;
                                    bool isSilent = ((flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0) || (dataPtr == IntPtr.Zero);

                                    if (fmtInfo.SampleRate == OUT_SAMPLE_RATE)
                                    {
                                        int neededOutBytes = nSrc * OUT_BYTES_PER_FRAME;
                                        if (outBuf.Length < neededOutBytes) outBuf = new byte[neededOutBytes];

                                        if (isSilent)
                                        {
                                            Array.Clear(outBuf, 0, neededOutBytes);
                                        }
                                        else
                                        {
                                            int neededRawBytes = nSrc * fmtInfo.BlockAlign;
                                            if (rawBuf.Length < neededRawBytes) rawBuf = new byte[neededRawBytes];
                                            Marshal.Copy(dataPtr, rawBuf, 0, neededRawBytes);
                                            ConvertDirectToS16Stereo(rawBuf, nSrc, fmtInfo, outBuf);
                                        }

                                        int framesToEmit = nSrc;
                                        if (durationMs > 0 && totalFramesWritten + framesToEmit > targetTotalFrames)
                                        {
                                            framesToEmit = (int)Math.Max(0, targetTotalFrames - totalFramesWritten);
                                        }
                                        if (framesToEmit > 0)
                                        {
                                            if (!WriteAllStdout(hStdOut, outBuf, framesToEmit * OUT_BYTES_PER_FRAME))
                                            {
                                                _stopRequested = true;
                                                break;
                                            }
                                            totalFramesWritten += framesToEmit;
                                        }
                                    }
                                    else
                                    {
                                        if (stereoL.Length < nSrc)
                                        {
                                            stereoL = new float[nSrc];
                                            stereoR = new float[nSrc];
                                        }

                                        if (isSilent)
                                        {
                                            Array.Clear(stereoL, 0, nSrc);
                                            Array.Clear(stereoR, 0, nSrc);
                                        }
                                        else
                                        {
                                            int neededRawBytes = nSrc * fmtInfo.BlockAlign;
                                            if (rawBuf.Length < neededRawBytes) rawBuf = new byte[neededRawBytes];
                                            Marshal.Copy(dataPtr, rawBuf, 0, neededRawBytes);
                                            DecodeToFloatStereo(rawBuf, nSrc, fmtInfo, stereoL, stereoR);
                                        }

                                        int maxOut = (int)Math.Ceiling(nSrc / resampleStep) + 4;
                                        int neededOutBytes = maxOut * OUT_BYTES_PER_FRAME;
                                        if (outBuf.Length < neededOutBytes) outBuf = new byte[neededOutBytes];

                                        int outFrames = 0;
                                        while (resamplePos < nSrc)
                                        {
                                            float sL;
                                            float sR;
                                            if (resamplePos < 0.0 && hasPrev)
                                            {
                                                double frac = resamplePos + 1.0;
                                                sL = (float)(prevL + (stereoL[0] - prevL) * frac);
                                                sR = (float)(prevR + (stereoR[0] - prevR) * frac);
                                            }
                                            else
                                            {
                                                int idx0 = (int)Math.Floor(resamplePos);
                                                if (idx0 < 0) idx0 = 0;
                                                int idx1 = idx0 + 1;
                                                if (idx1 >= nSrc) idx1 = nSrc - 1;
                                                double frac = resamplePos - idx0;
                                                sL = (float)(stereoL[idx0] + (stereoL[idx1] - stereoL[idx0]) * frac);
                                                sR = (float)(stereoR[idx0] + (stereoR[idx1] - stereoR[idx0]) * frac);
                                            }

                                            int off = outFrames * 4;
                                            WriteS16Sample(outBuf, off, sL);
                                            WriteS16Sample(outBuf, off + 2, sR);
                                            outFrames++;
                                            resamplePos += resampleStep;
                                        }

                                        prevL = stereoL[nSrc - 1];
                                        prevR = stereoR[nSrc - 1];
                                        hasPrev = true;
                                        resamplePos -= nSrc;

                                        if (durationMs > 0 && totalFramesWritten + outFrames > targetTotalFrames)
                                        {
                                            outFrames = (int)Math.Max(0, targetTotalFrames - totalFramesWritten);
                                        }
                                        if (outFrames > 0)
                                        {
                                            if (!WriteAllStdout(hStdOut, outBuf, outFrames * OUT_BYTES_PER_FRAME))
                                            {
                                                _stopRequested = true;
                                                break;
                                            }
                                            totalFramesWritten += outFrames;
                                        }
                                    }
                                }
                            }
                            finally
                            {
                                captureClient.ReleaseBuffer(numFrames);
                            }

                            if (_stopRequested || (durationMs > 0 && totalFramesWritten >= targetTotalFrames))
                            {
                                break;
                            }

                            hr = captureClient.GetNextPacketSize(out packetFrames);
                            if (hr != 0)
                            {
                                Console.Error.WriteLine("[AudioLoopbackHelper] GetNextPacketSize(loop) hr=0x" + hr.ToString("X8") + ", reinitializing...");
                                needReinit = true;
                                break;
                            }
                        }

                        if (_stopRequested || needReinit) break;

                        if (!gotAnyAudio)
                        {
                            if (!emitSilenceForDeficit()) break;
                        }

                        if (_stopRequested || (durationMs > 0 && totalFramesWritten >= targetTotalFrames))
                        {
                            break;
                        }

                        Thread.Sleep(8);
                    }

                    releaseAudioResources();

                    if (needReinit && !_stopRequested)
                    {
                        // Emit a small silence transition chunk so stdout stays continuous during device switch
                        if (!WriteAllStdout(hStdOut, silenceChunk, silenceChunk.Length))
                        {
                            _stopRequested = true;
                            break;
                        }
                        totalFramesWritten += 480;
                        Thread.Sleep(50);
                        continue;
                    }

                    break;
                }

                return 0;
            }
            catch (IOException)
            {
                // Broken pipe when ffmpeg closes stdin — normal clean shutdown
                return 0;
            }
            catch (ObjectDisposedException)
            {
                return 0;
            }
            catch (Exception ex)
            {
                Console.Error.WriteLine("[AudioLoopbackHelper] Error: " + ex.Message);
                return 1;
            }
            finally
            {
                releaseAudioResources();
            }
        }

        private static void ConvertDirectToS16Stereo(byte[] raw, int frames, AudioFormatInfo fmt, byte[] dst)
        {
            int ch = fmt.Channels;
            int bytesPerSample = fmt.BitsPerSample / 8;
            int blockAlign = fmt.BlockAlign;

            for (int i = 0; i < frames; i++)
            {
                int baseOff = i * blockAlign;
                float left;
                float right;
                ReadStereoSample(raw, baseOff, ch, bytesPerSample, fmt.IsFloat, out left, out right);
                int dstOff = i * 4;
                WriteS16Sample(dst, dstOff, left);
                WriteS16Sample(dst, dstOff + 2, right);
            }
        }

        private static void DecodeToFloatStereo(byte[] raw, int frames, AudioFormatInfo fmt, float[] dstL, float[] dstR)
        {
            int ch = fmt.Channels;
            int bytesPerSample = fmt.BitsPerSample / 8;
            int blockAlign = fmt.BlockAlign;

            for (int i = 0; i < frames; i++)
            {
                int baseOff = i * blockAlign;
                float left;
                float right;
                ReadStereoSample(raw, baseOff, ch, bytesPerSample, fmt.IsFloat, out left, out right);
                dstL[i] = left;
                dstR[i] = right;
            }
        }

        private static void ReadStereoSample(byte[] raw, int baseOff, int channels, int bytesPerSample, bool isFloat, out float left, out float right)
        {
            if (channels == 1)
            {
                float m = ReadSampleFloat(raw, baseOff, bytesPerSample, isFloat);
                left = m;
                right = m;
            }
            else if (channels >= 6)
            {
                float fl = ReadSampleFloat(raw, baseOff, bytesPerSample, isFloat);
                float fr = ReadSampleFloat(raw, baseOff + bytesPerSample, bytesPerSample, isFloat);
                float fc = ReadSampleFloat(raw, baseOff + 2 * bytesPerSample, bytesPerSample, isFloat);
                float bl = ReadSampleFloat(raw, baseOff + 4 * bytesPerSample, bytesPerSample, isFloat);
                float br = ReadSampleFloat(raw, baseOff + 5 * bytesPerSample, bytesPerSample, isFloat);
                left = fl + 0.7071f * fc + 0.5f * bl;
                right = fr + 0.7071f * fc + 0.5f * br;
            }
            else
            {
                left = ReadSampleFloat(raw, baseOff, bytesPerSample, isFloat);
                right = ReadSampleFloat(raw, baseOff + bytesPerSample, bytesPerSample, isFloat);
            }
        }

        private static float ReadSampleFloat(byte[] raw, int offset, int bytesPerSample, bool isFloat)
        {
            if (isFloat)
            {
                if (bytesPerSample == 4)
                {
                    return BitConverter.ToSingle(raw, offset);
                }
                if (bytesPerSample == 8)
                {
                    return (float)BitConverter.ToDouble(raw, offset);
                }
            }
            else
            {
                if (bytesPerSample == 2)
                {
                    short s = (short)(raw[offset] | (raw[offset + 1] << 8));
                    return s / 32768f;
                }
                if (bytesPerSample == 3)
                {
                    int v = raw[offset] | (raw[offset + 1] << 8) | ((sbyte)raw[offset + 2] << 16);
                    return v / 8388608f;
                }
                if (bytesPerSample == 4)
                {
                    int v = BitConverter.ToInt32(raw, offset);
                    return v / 2147483648f;
                }
                if (bytesPerSample == 1)
                {
                    return (raw[offset] - 128) / 128f;
                }
            }
            return 0f;
        }

        private static void WriteS16Sample(byte[] dst, int offset, float sample)
        {
            if (sample > 1.0f) sample = 1.0f;
            else if (sample < -1.0f) sample = -1.0f;
            int scaled = (int)Math.Round(sample * 32767.0f);
            if (scaled > 32767) scaled = 32767;
            else if (scaled < -32768) scaled = -32768;
            short s = (short)scaled;
            dst[offset] = (byte)(s & 0xFF);
            dst[offset + 1] = (byte)((s >> 8) & 0xFF);
        }
    }
}
