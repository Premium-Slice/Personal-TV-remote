// Starts the app with its own copy of Java. Built twice: with CLI for tv.exe, and without it for the window.
#include <windows.h>
#include <shellapi.h>
#include <stdio.h>
#include <wchar.h>

#define ROOM 32767

static void fail(const wchar_t *text) {
#ifdef CLI
    fwprintf(stderr, L"%ls\n", text);
#else
    MessageBoxW(NULL, text, L"TV Remote", MB_ICONERROR);
#endif
    ExitProcess(1);
}

static int start(void) {
    static wchar_t folder[ROOM], command[ROOM], arguments[ROOM];
    DWORD length = GetModuleFileNameW(NULL, folder, ROOM);
    if (length == 0 || length >= ROOM - 512) fail(L"TV Remote couldn't find its own folder.");
    *wcsrchr(folder, L'\\') = 0;

    // Java could lose letters in arguments, so they travel in the environment instead.
    int count = 0;
    size_t used = 0;
    wchar_t **words = CommandLineToArgvW(GetCommandLineW(), &count);
    for (int i = 1; words && i < count; i++) {
        size_t size = wcslen(words[i]);
        if (used + size + 2 >= ROOM) fail(L"That command is too long.");
        arguments[used++] = 0x1F;
        wmemcpy(arguments + used, words[i], size);
        used += size;
    }
    arguments[used] = 0;
    SetEnvironmentVariableW(L"TV_REMOTE_ARGS", arguments);
    // Settings for other Java programs don't belong here.
    SetEnvironmentVariableW(L"JAVA_TOOL_OPTIONS", NULL);
    SetEnvironmentVariableW(L"_JAVA_OPTIONS", NULL);
    SetEnvironmentVariableW(L"JDK_JAVA_OPTIONS", NULL);

#ifdef CLI
    const wchar_t *format = L"\"%ls\\runtime\\bin\\java.exe\" -Xshare:auto -XX:+DisplayVMOutputToStderr -XX:TieredStopAtLevel=1 -XX:+UseSerialGC "
                            L"-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -cp \"%ls\\app\\*\" tvremote.app.CliKt";
#else
    const wchar_t *format = L"\"%ls\\runtime\\bin\\javaw.exe\" -XX:+UseSerialGC -Xmx512m -cp \"%ls\\app\\*\" tvremote.app.WindowKt";
#endif
    if (_snwprintf(command, ROOM, format, folder, folder) < 0) fail(L"TV Remote's folder name is too long.");

    STARTUPINFOW startup = {.cb = sizeof startup};
    PROCESS_INFORMATION process;
#ifdef CLI
    UINT page = GetConsoleOutputCP();
    SetConsoleOutputCP(CP_UTF8);
    startup.dwFlags = STARTF_USESTDHANDLES;
    startup.hStdInput = GetStdHandle(STD_INPUT_HANDLE);
    startup.hStdOutput = GetStdHandle(STD_OUTPUT_HANDLE);
    startup.hStdError = GetStdHandle(STD_ERROR_HANDLE);
#endif
    if (!CreateProcessW(NULL, command, NULL, NULL, TRUE, 0, NULL, NULL, &startup, &process)) {
        fail(L"TV Remote couldn't start. Install it again.");
    }
    DWORD code = 0;
#ifdef CLI
    WaitForSingleObject(process.hProcess, INFINITE);
    GetExitCodeProcess(process.hProcess, &code);
    if (page) SetConsoleOutputCP(page);
#endif
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);
    return (int)code;
}

#ifdef CLI
int wmain(void) { return start(); }
#else
int WINAPI wWinMain(HINSTANCE self, HINSTANCE before, PWSTR line, int show) { return start(); }
#endif
