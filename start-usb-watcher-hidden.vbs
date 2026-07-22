Option Explicit

Dim shell, fileSystem, projectRoot, watcher, command
Set shell = CreateObject("WScript.Shell")
Set fileSystem = CreateObject("Scripting.FileSystemObject")

projectRoot = fileSystem.GetParentFolderName(WScript.ScriptFullName)
watcher = fileSystem.BuildPath(projectRoot, "usb-watcher.ps1")
command = "powershell.exe -NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File """ & watcher & """"

shell.CurrentDirectory = projectRoot
shell.Run command, 0, False
