use std::{
    fs,
    io::{self, BufRead, BufReader, Read, Write},
    path::Path,
    process::{Command, Stdio},
};

fn append(path: &Path, line: &str, limit: u64) -> io::Result<()> {
    let size = line.len() as u64 + 1;
    if size > limit {
        return Ok(());
    }
    if path.exists() && path.metadata()?.len() + size > limit {
        let previous = path.with_extension("log.1");
        if previous.exists() {
            fs::rename(&previous, path.with_extension("log.2"))?;
        }
        fs::rename(path, previous)?;
    }
    let mut file = fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)?;
    writeln!(file, "{line}")
}

pub fn log(line: &str) {
    static LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _guard = LOCK.lock().unwrap();
    eprintln!("{line}");
    let _ = append(Path::new(".local/admin/admin.log"), line, 10 * 1024 * 1024);
}

// 由系统在管理进程退出时回收 Agent，包括从任务管理器结束进程的情况。
#[cfg(windows)]
fn agent_job(child: &std::process::Child) -> io::Result<std::os::windows::io::OwnedHandle> {
    use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
    use windows_sys::Win32::System::JobObjects::*;
    let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
    limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    // SAFETY: 匿名作业句柄只交给 OwnedHandle 一次。设置与绑定期间两个句柄和 limits 均有效。
    unsafe {
        let raw = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if raw.is_null() {
            return Err(io::Error::last_os_error());
        }
        let job = OwnedHandle::from_raw_handle(raw);
        if SetInformationJobObject(
            raw,
            JobObjectExtendedLimitInformation,
            std::ptr::from_ref(&limits).cast(),
            std::mem::size_of_val(&limits) as u32,
        ) == 0
            || AssignProcessToJobObject(raw, child.as_raw_handle()) == 0
        {
            return Err(io::Error::last_os_error());
        }
        Ok(job)
    }
}

// 子进程可能持续输出而不换行。只保留前 8 KiB，丢弃余下字节直到下一行。
fn capture_agent(mut input: impl BufRead, mut emit: impl FnMut(&str)) -> io::Result<()> {
    const LIMIT: usize = 8192;
    let mut bytes = Vec::with_capacity(LIMIT);
    loop {
        bytes.clear();
        let size = (&mut input)
            .take(LIMIT as u64)
            .read_until(b'\n', &mut bytes)?;
        if size == 0 {
            return Ok(());
        }
        let line = String::from_utf8_lossy(&bytes);
        emit(line[..line.floor_char_boundary(LIMIT)].trim_end_matches(['\r', '\n']));
        if size == LIMIT && !bytes.ends_with(b"\n") {
            input.skip_until(b'\n')?;
        }
    }
}

pub fn start_agent(exe: &str, project: &str) -> io::Result<()> {
    let mut command = Command::new(exe);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x08000000);
    }
    let mut child = command
        .current_dir(".local/admin")
        .env_remove("DATABASE_URL")
        .args([
            "--agent",
            "--config.file=agent.yml",
            "--web.listen-address=127.0.0.1:18795",
        ])
        .arg(format!("--storage.agent.path={project}-wal"))
        .stderr(Stdio::piped())
        .spawn()?;
    #[cfg(windows)]
    let job = agent_job(&child).inspect_err(|_| {
        let _ = child.kill();
    })?;
    let stderr = child.stderr.take().unwrap();
    std::thread::spawn(move || {
        #[cfg(windows)]
        let _job = job;
        let _ = capture_agent(BufReader::new(stderr), |line| {
            let _ = append(Path::new(".local/admin/agent.log"), line, 10 * 1024 * 1024);
        });
        let _ = child.wait();
        log("Prometheus Agent 已退出，请检查 agent.log");
    });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn agent_lines_keep_bounded_utf8_and_resume_after_truncation() {
        let mut data = vec![b'a'; 8192];
        data.push(b'\n');
        data.extend([0xff; 16384]);
        data.extend(b"omitted\r\nvalid\r\nlast");
        let mut lines = vec![];
        capture_agent(BufReader::with_capacity(13, data.as_slice()), |line| {
            lines.push(line.to_owned())
        })
        .unwrap();
        assert_eq!(lines.len(), 4);
        assert_eq!(lines[0], "a".repeat(8192));
        assert_eq!(lines[1], "\u{fffd}".repeat(8192 / 3));
        assert_eq!(lines[2..], ["valid", "last"]);
    }

    #[test]
    fn rotate_utf8_logs_by_bytes_across_restarts() {
        let dir = std::env::temp_dir().join(format!("youpu-log-{}", rand::random::<u64>()));
        fs::create_dir(&dir).unwrap();
        let file = dir.join("agent.log");
        for i in 1..=5 {
            append(&file, &format!("记录{i}"), 10).unwrap();
        }
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 3);
        for (name, i) in [("agent.log", 5), ("agent.log.1", 4), ("agent.log.2", 3)] {
            let path = dir.join(name);
            assert_eq!(fs::read_to_string(&path).unwrap(), format!("记录{i}\n"));
            fs::remove_file(path).unwrap();
        }
        fs::remove_dir(dir).unwrap();
    }
}
