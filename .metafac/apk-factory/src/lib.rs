use futures::executor::block_on;
use metafac::command_output::{CommandOutput, CommandOutputOptions, CommandRunner};
use metafac::workflow::{
    FailureKind, WorkflowAction, WorkflowDefinition, WorkflowEffect, WorkflowOperationError,
    WorkflowOutput, WorkflowRunOptions, WorkflowSchema, WorkflowStep, WorkflowTransition,
    run_workflow, validate_workflow,
};
use std::path::{Path, PathBuf};
use std::sync::Arc;

const TEST_TASK: &str = ":composeApp:testDebugUnitTest";
const APK_TASK: &str = ":composeApp:assembleDebug";
const APK_RELATIVE_PATH: &str = "composeApp/build/outputs/apk/debug/composeApp-debug.apk";
const GRADLE_TIMEOUT_MS: u64 = 20 * 60 * 1_000;
const LOG_TAIL_LINES: usize = 30;

pub fn run_factory<R>(repository: &Path, runner: Arc<R>) -> Result<PathBuf, String>
where
    R: CommandRunner + Send + Sync + 'static,
{
    let root = repository
        .canonicalize()
        .map_err(|error| format!("Could not resolve repository root: {error}"))?;
    if !root.join("settings.gradle.kts").is_file() {
        return Err("Run the APK factory from the MastoSky repository root.".into());
    }
    let wrapper = if cfg!(windows) {
        root.join("gradlew.bat")
    } else {
        root.join("gradlew")
    };
    if !wrapper.is_file() {
        return Err(format!("Gradle wrapper is missing: {}", wrapper.display()));
    }

    let workflow = build_workflow(root.clone(), runner)?;
    let options = WorkflowRunOptions {
        output: WorkflowOutput::Silent,
        persistence: None,
        ..WorkflowRunOptions::default()
    };
    block_on(run_workflow(&workflow, serde_json::json!({}), options))
        .map_err(|error| format!("APK factory failed: {error}"))?;
    Ok(root.join(APK_RELATIVE_PATH))
}

fn build_workflow<R>(root: PathBuf, runner: Arc<R>) -> Result<WorkflowDefinition, String>
where
    R: CommandRunner + Send + Sync + 'static,
{
    let mut tests = WorkflowStep::new(
        "Android unit tests",
        "Run the fixed Android unit-test task before building an APK.",
    );
    tests.action = Some(gradle_action(root.clone(), TEST_TASK, Arc::clone(&runner)));
    tests.next = Some(WorkflowTransition::Step("Assemble debug APK".into()));

    let mut assemble = WorkflowStep::new(
        "Assemble debug APK",
        "Build the Android debug variant with fixed Gradle arguments.",
    );
    assemble.action = Some(gradle_action(root.clone(), APK_TASK, runner));
    assemble.next = Some(WorkflowTransition::Step("Verify APK output".into()));

    let mut verify = WorkflowStep::new(
        "Verify APK output",
        "Require the expected debug APK to be a non-empty regular file.",
    );
    verify.action = Some(verify_apk_action(root));

    let mut workflow = WorkflowDefinition::new(
        "MastoSky debug APK factory",
        "Runs required Android unit tests, assembles the debug APK, then checks the artifact.",
        "Android unit tests",
        vec![tests, assemble, verify],
    );
    workflow.max_step_executions = Some(3);
    validate_workflow(&workflow)?;
    Ok(workflow)
}

fn gradle_action<R>(root: PathBuf, task: &'static str, runner: Arc<R>) -> Arc<WorkflowAction>
where
    R: CommandRunner + Send + Sync + 'static,
{
    let schema = WorkflowSchema::object(Vec::<String>::new(), Vec::<String>::new());
    Arc::new(
        WorkflowAction::new(
            format!("run-{task}"),
            format!("Run {task}"),
            "Invoke the repository's pinned Gradle wrapper with a fixed task, timeout, and bounded failure tail.",
            schema.clone(),
            schema,
            move |_, _, _| {
                let root = root.clone();
                let runner = Arc::clone(&runner);
                Box::pin(async move {
                    let (file, args) = gradle_command(task);
                    let output = runner
                        .run(&CommandOutputOptions {
                            file,
                            args,
                            cwd: root.clone(),
                            tail_lines: Some(LOG_TAIL_LINES),
                            timeout_ms: Some(GRADLE_TIMEOUT_MS),
                            print_tail: false,
                        })
                        .map_err(|error| {
                            WorkflowOperationError::new(format!(
                                "Could not launch Gradle task {task}: {error}"
                            ))
                        })?;
                    ensure_gradle_succeeded(task, &output)?;
                    println!("PASS: {task} ({} output lines)", output.line_count);
                    Ok(())
                })
            },
        )
        .with_effects([WorkflowEffect::LocalExecution, WorkflowEffect::LocalWrite]),
    )
}

fn ensure_gradle_succeeded(
    task: &str,
    output: &CommandOutput,
) -> Result<(), WorkflowOperationError> {
    let log_reference = if output.output_file.as_os_str().is_empty() {
        String::new()
    } else {
        format!("; full log: {}", output.output_file.display())
    };
    if output.timed_out {
        return Err(WorkflowOperationError::typed(
            FailureKind::Timeout,
            format!("Gradle task {task} exceeded the 20-minute limit{log_reference}"),
        ));
    }
    if let Some(code) = &output.launch_error_code {
        let kind = if code == "ENOENT" {
            FailureKind::ToolNotFound
        } else {
            FailureKind::MalformedOutput
        };
        return Err(WorkflowOperationError::typed(
            kind,
            format!("Gradle wrapper could not be launched ({code}){log_reference}"),
        ));
    }
    if output.exit_code != 0 {
        let tail = output.tail.join("\n");
        return Err(WorkflowOperationError::typed(
            FailureKind::TestFailure,
            format!(
                "Gradle task {task} failed (exit {}){log_reference}\n{tail}",
                output.exit_code
            ),
        ));
    }
    Ok(())
}

fn verify_apk_action(root: PathBuf) -> Arc<WorkflowAction> {
    let schema = WorkflowSchema::object(Vec::<String>::new(), Vec::<String>::new());
    Arc::new(
        WorkflowAction::new(
            "verify-apk-output",
            "Verify APK output",
            "Check the fixed debug APK path is a non-empty regular file.",
            schema.clone(),
            schema,
            move |_, _, _| {
                let path = root.join(APK_RELATIVE_PATH);
                Box::pin(async move {
                    let metadata = std::fs::metadata(&path).map_err(|error| {
                        WorkflowOperationError::new(format!(
                            "Expected debug APK is missing or unreadable at {}: {error}",
                            path.display()
                        ))
                    })?;
                    if !metadata.is_file() || metadata.len() == 0 {
                        return Err(WorkflowOperationError::new(format!(
                            "Expected a non-empty debug APK at {}",
                            path.display()
                        )));
                    }
                    println!("PASS: APK output ({} bytes)", metadata.len());
                    Ok(())
                })
            },
        )
        .with_effects([WorkflowEffect::ReadOnly]),
    )
}

#[cfg(not(windows))]
fn gradle_command(task: &str) -> (PathBuf, Vec<String>) {
    (
        PathBuf::from("./gradlew"),
        vec!["--no-daemon".into(), "--console=plain".into(), task.into()],
    )
}

#[cfg(windows)]
fn gradle_command(task: &str) -> (PathBuf, Vec<String>) {
    let command = std::env::var_os("ComSpec").unwrap_or_else(|| "cmd.exe".into());
    (
        PathBuf::from(command),
        vec![
            "/d".into(),
            "/s".into(),
            "/c".into(),
            format!("\"gradlew.bat --no-daemon --console=plain {task}\""),
        ],
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use metafac::command_output::CommandOutputError;
    use std::sync::Mutex;

    struct FakeRunner {
        calls: Mutex<Vec<CommandOutputOptions>>,
        fail_task: Option<&'static str>,
        missing_tool: bool,
        create_apk: bool,
    }

    impl FakeRunner {
        fn successful(create_apk: bool) -> Self {
            Self {
                calls: Mutex::new(Vec::new()),
                fail_task: None,
                missing_tool: false,
                create_apk,
            }
        }
    }

    impl CommandRunner for FakeRunner {
        fn run(&self, options: &CommandOutputOptions) -> Result<CommandOutput, CommandOutputError> {
            self.calls.lock().unwrap().push(options.clone());
            let task = options.args.last().map(String::as_str).unwrap_or_default();
            if self.create_apk && task == APK_TASK {
                let path = options.cwd.join(APK_RELATIVE_PATH);
                std::fs::create_dir_all(path.parent().unwrap()).unwrap();
                std::fs::write(path, b"test debug apk").unwrap();
            }
            let failing = self.fail_task == Some(task);
            Ok(CommandOutput {
                exit_code: i32::from(failing),
                output_file: options.cwd.join("fake-gradle.log"),
                line_count: 1,
                tail: if failing {
                    vec!["simulated Gradle failure".into()]
                } else {
                    Vec::new()
                },
                timed_out: false,
                launch_error_code: self.missing_tool.then(|| "ENOENT".into()),
            })
        }
    }

    fn test_root() -> tempfile::TempDir {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(
            root.path().join("settings.gradle.kts"),
            "rootProject.name = \"test\"",
        )
        .unwrap();
        let wrapper = if cfg!(windows) {
            "gradlew.bat"
        } else {
            "gradlew"
        };
        std::fs::write(root.path().join(wrapper), "fake wrapper").unwrap();
        root
    }

    #[test]
    fn successful_factory_runs_fixed_gates_in_order_and_returns_apk() {
        let root = test_root();
        let runner = Arc::new(FakeRunner::successful(true));

        let apk = run_factory(root.path(), Arc::clone(&runner)).unwrap();

        assert_eq!(apk, root.path().join(APK_RELATIVE_PATH));
        let calls = runner.calls.lock().unwrap();
        assert_eq!(calls.len(), 2);
        assert!(calls[0].args.iter().any(|arg| arg == TEST_TASK));
        assert!(calls[1].args.iter().any(|arg| arg == APK_TASK));
        assert_eq!(calls[0].timeout_ms, Some(GRADLE_TIMEOUT_MS));
        assert_eq!(calls[0].tail_lines, Some(LOG_TAIL_LINES));
    }

    #[test]
    fn failed_unit_tests_stop_before_assembly() {
        let root = test_root();
        let runner = Arc::new(FakeRunner {
            calls: Mutex::new(Vec::new()),
            fail_task: Some(TEST_TASK),
            missing_tool: false,
            create_apk: false,
        });

        let error = run_factory(root.path(), Arc::clone(&runner)).unwrap_err();

        assert!(error.contains("simulated Gradle failure"));
        assert_eq!(runner.calls.lock().unwrap().len(), 1);
    }

    #[test]
    fn unavailable_gradle_is_a_visible_failure() {
        let root = test_root();
        let runner = Arc::new(FakeRunner {
            calls: Mutex::new(Vec::new()),
            fail_task: None,
            missing_tool: true,
            create_apk: false,
        });

        let error = run_factory(root.path(), runner).unwrap_err();

        assert!(error.contains("could not be launched (ENOENT)"));
    }

    #[test]
    fn missing_apk_output_fails_after_successful_gradle_tasks() {
        let root = test_root();
        let runner = Arc::new(FakeRunner::successful(false));

        let error = run_factory(root.path(), Arc::clone(&runner)).unwrap_err();

        assert!(error.contains("Expected debug APK is missing"));
        assert_eq!(runner.calls.lock().unwrap().len(), 2);
    }
}
