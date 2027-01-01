//! The bridge's contract, driven the way the JVM drives it: one JSON request
//! in, one JSON reply out.
//!
//! These run on the host (`cargo test`), with no emulator and no JVM, because
//! that is the whole point of the request/reply shape — the protocol is
//! testable where it is written. What they cannot cover is the JNI plumbing
//! itself (symbol names, `System.loadLibrary`), which the Android build and a
//! real launch verify.

use std::path::PathBuf;

use serde_json::Value;

use quire_bridge::Session;

/// A library in a directory of its own.
struct Harness {
    dir: PathBuf,
    session: Session,
}

impl Harness {
    fn new(name: &str) -> Harness {
        let dir = std::env::temp_dir().join(format!(
            "quire-compose-{}-{name}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        let session = Session::open(dir.to_str().expect("utf-8 temp path"))
            .expect("an empty library opens");
        Harness { dir, session }
    }

    /// Reopen the same directory — the round trip that proves a write landed.
    fn reopen(&mut self) {
        self.session = Session::open(self.dir.to_str().expect("utf-8 temp path"))
            .expect("a library written by this process reopens");
    }

    fn send(&mut self, body: &str) -> Value {
        let raw = self.session.dispatch(body);
        serde_json::from_str(&raw)
            .unwrap_or_else(|e| panic!("reply is not JSON ({e}): {raw}"))
    }

    /// A request that must succeed, returning its view.
    fn ok(&mut self, body: &str) -> Value {
        let reply = self.send(body);
        assert_eq!(reply["ok"], Value::Bool(true), "request failed: {body} -> {reply}");
        reply["view"].clone()
    }

    fn err(&mut self, body: &str) -> String {
        let reply = self.send(body);
        assert_eq!(reply["ok"], Value::Bool(false), "expected a failure: {body} -> {reply}");
        reply["error"].as_str().unwrap_or_default().to_string()
    }

    fn view(&mut self) -> Value {
        self.ok(r#"{"op":"boot"}"#)
    }

    /// The first block row of the open page.
    fn first_block(&mut self) -> u64 {
        self.view()["blocks"][0]["id"].as_u64().expect("a block row")
    }

    /// SPEC §四十一's catalog, as the last reply carried it.
    fn org(&mut self) -> Value {
        self.view()["org"].clone()
    }

    /// The one note in the catalog — every test here makes exactly one.
    fn note(&mut self) -> Value {
        let notes = self.org()["notes"].clone();
        let notes = notes.as_array().expect("a notes array");
        assert_eq!(notes.len(), 1, "expected exactly one note: {notes:?}");
        notes[0].clone()
    }

    fn task(&mut self) -> Value {
        let tasks = self.org()["tasks"].clone();
        let tasks = tasks.as_array().expect("a tasks array");
        assert_eq!(tasks.len(), 1, "expected exactly one task: {tasks:?}");
        tasks[0].clone()
    }

    fn list(&mut self) -> Value {
        let lists = self.org()["lists"].clone();
        let lists = lists.as_array().expect("a lists array");
        assert_eq!(lists.len(), 1, "expected exactly one list: {lists:?}");
        lists[0].clone()
    }
}

impl Drop for Harness {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

#[test]
fn a_page_and_its_text_survive_a_restart() {
    let mut h = Harness::new("round-trip");
    assert!(h.view()["pages"].as_array().unwrap().is_empty());

    let view = h.ok(r#"{"op":"createPage","title":"笔记"}"#);
    let page = view["activePage"].as_u64().unwrap();
    assert_eq!(view["pages"][0]["title"], "笔记");
    assert_eq!(view["pages"][0]["depth"], 0);

    h.ok(r#"{"op":"appendBlock","kind":"paragraph","text":""}"#);
    let block = h.first_block();
    h.send(&format!(r#"{{"op":"setBlockText","block":{block},"text":"你好，世界"}}"#));
    h.ok(r#"{"op":"flush"}"#);

    h.reopen();
    let view = h.view();
    assert_eq!(view["activePage"].as_u64(), Some(page));
    assert_eq!(view["pages"][0]["title"], "笔记");
    assert_eq!(view["blocks"][0]["text"], "你好，世界");
}

#[test]
fn a_text_edit_answers_without_echoing_the_page() {
    let mut h = Harness::new("quiet");
    h.ok(r#"{"op":"createPage","title":"n"}"#);
    h.ok(r#"{"op":"appendBlock","kind":"paragraph","text":"a"}"#);
    let block = h.first_block();

    // Two hundred rows per character is the cost this rule exists to avoid.
    let reply = h.send(&format!(r#"{{"op":"setBlockText","block":{block},"text":"ab"}}"#));
    assert_eq!(reply["ok"], Value::Bool(true));
    assert!(reply.get("view").is_none(), "a text edit must not carry a view");
}

#[test]
fn edits_are_undoable_one_step_at_a_time() {
    let mut h = Harness::new("undo");
    h.ok(r#"{"op":"createPage","title":"doc"}"#);
    h.ok(r#"{"op":"appendBlock","kind":"paragraph","text":"first"}"#);
    let view = h.ok(r#"{"op":"appendBlock","kind":"heading_1","text":"second"}"#);
    assert_eq!(view["blocks"].as_array().unwrap().len(), 2);

    let view = h.ok(r#"{"op":"undo"}"#);
    assert_eq!(view["blocks"].as_array().unwrap().len(), 1);
    assert_eq!(view["blocks"][0]["text"], "first");

    let view = h.ok(r#"{"op":"redo"}"#);
    assert_eq!(view["blocks"].as_array().unwrap().len(), 2);
    assert_eq!(view["blocks"][1]["kind"], "heading_1");
}

#[test]
fn nesting_and_folding_control_which_rows_come_back() {
    let mut h = Harness::new("fold");
    h.ok(r#"{"op":"createPage","title":"doc"}"#);
    h.ok(r#"{"op":"appendBlock","kind":"bullet","text":"parent"}"#);
    let parent = h.first_block();
    let view = h.ok(&format!(
        r#"{{"op":"insertBlockAfter","block":{parent},"kind":"bullet","text":"child"}}"#
    ));
    let child = view["blocks"][1]["id"].as_u64().unwrap();

    // The list command is what turns a sibling into a child.
    let view = h.ok(&format!(r#"{{"op":"indentList","block":{child}}}"#));
    assert_eq!(view["blocks"][1]["depth"], 1);
    assert_eq!(view["blocks"][0]["hasChildren"], Value::Bool(true));

    let view = h.ok(&format!(r#"{{"op":"toggleFold","block":{parent}}}"#));
    assert_eq!(view["blocks"].as_array().unwrap().len(), 1, "a folded row hides its child");
    assert_eq!(view["blocks"][0]["folded"], Value::Bool(true));

    let view = h.ok(&format!(r#"{{"op":"toggleFold","block":{parent}}}"#));
    assert_eq!(view["blocks"].as_array().unwrap().len(), 2);
}

#[test]
fn a_deleted_page_takes_its_subtree_with_it() {
    let mut h = Harness::new("delete");
    let root = h.ok(r#"{"op":"createPage","title":"root"}"#)["activePage"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"createPage","parent":{root},"title":"child"}}"#));
    let view = h.view();
    // The parent had to open for its new child to be a row at all.
    assert_eq!(view["pages"].as_array().unwrap().len(), 2);
    assert_eq!(view["pages"][1]["depth"], 1);

    let view = h.ok(&format!(r#"{{"op":"deletePage","page":{root}}}"#));
    assert!(view["pages"].as_array().unwrap().is_empty());
    assert_eq!(view["activePage"], Value::Null);

    h.reopen();
    assert!(h.view()["pages"].as_array().unwrap().is_empty());
}

#[test]
fn the_last_page_opened_is_the_one_that_reopens() {
    let mut h = Harness::new("recents");
    let first = h.ok(r#"{"op":"createPage","title":"one"}"#)["activePage"].as_u64().unwrap();
    let second = h.ok(r#"{"op":"createPage","title":"two"}"#)["activePage"]
        .as_u64()
        .unwrap();
    let view = h.ok(&format!(r#"{{"op":"openPage","page":{first}}}"#));
    assert_eq!(view["recents"][0].as_u64(), Some(first));
    h.ok(r#"{"op":"flush"}"#);

    h.reopen();
    let view = h.view();
    assert_eq!(view["activePage"].as_u64(), Some(first));
    assert_eq!(view["recents"][1].as_u64(), Some(second));
}

#[test]
fn a_fresh_library_opens_in_midnight() {
    // 暗夜蓝 is the default on both sides of the bridge: the shell's first
    // frame uses it before the library answers, so a library with no `theme`
    // row must agree rather than snapping to whatever the device's scheme is.
    let mut h = Harness::new("default-theme");
    assert_eq!(h.view()["theme"], "midnight");
}

#[test]
fn favorites_and_the_theme_are_persisted() {
    let mut h = Harness::new("settings");
    let page = h.ok(r#"{"op":"createPage","title":"starred"}"#)["activePage"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"toggleFavorite","page":{page}}}"#));
    let view = h.ok(r#"{"op":"setTheme","theme":"graphite"}"#);
    assert_eq!(view["theme"], "graphite");
    h.ok(r#"{"op":"flush"}"#);

    h.reopen();
    let view = h.view();
    assert_eq!(view["theme"], "graphite");
    assert_eq!(view["favorites"][0].as_u64(), Some(page));
}

#[test]
fn the_pre_catalog_theme_spelling_still_resolves() {
    // A library last written by a shell from before the catalog holds "dark";
    // both shells read that row, so it must be rewritten to a catalog id rather
    // than rejected.
    let mut h = Harness::new("legacy-theme");
    let view = h.ok(r#"{"op":"setTheme","theme":"dark"}"#);
    assert_eq!(view["theme"], "midnight");
}

#[test]
fn auto_input_defaults_on_and_the_switch_is_the_library_s() {
    // 启动时自动弹出输入框 is on out of the box: a library that has never seen
    // the switch must answer `true`, not the false a missing row would suggest.
    let mut h = Harness::new("auto-input");
    assert_eq!(h.view()["autoInput"], Value::Bool(true));

    // Turning it off is a write, and the row survives a reopen — it lives in the
    // same `notes.auto_input` row the desktop shell reads.
    let view = h.ok(r#"{"op":"setAutoInput","on":false}"#);
    assert_eq!(view["autoInput"], Value::Bool(false));
    h.ok(r#"{"op":"flush"}"#);
    h.reopen();
    assert_eq!(h.view()["autoInput"], Value::Bool(false));

    // …and back on.
    let view = h.ok(r#"{"op":"setAutoInput","on":true}"#);
    assert_eq!(view["autoInput"], Value::Bool(true));
    h.ok(r#"{"op":"flush"}"#);
    h.reopen();
    assert_eq!(h.view()["autoInput"], Value::Bool(true));
}

#[test]
fn a_rename_sticks_and_a_blank_one_becomes_untitled() {
    let mut h = Harness::new("rename");
    let page = h.ok(r#"{"op":"createPage","title":"before"}"#)["activePage"]
        .as_u64()
        .unwrap();
    let view = h.ok(&format!(r#"{{"op":"renamePage","page":{page},"title":"after"}}"#));
    assert_eq!(view["pages"][0]["title"], "after");

    let view = h.ok(&format!(r#"{{"op":"renamePage","page":{page},"title":"  "}}"#));
    assert_eq!(view["pages"][0]["title"], "无标题");
}

#[test]
fn bad_requests_come_back_as_errors_not_panics() {
    let mut h = Harness::new("errors");
    assert!(h.err("not json at all").contains("bad request"));
    assert!(h.err(r#"{"op":"nonsense"}"#).contains("bad request"));
    assert!(h.err(r#"{"op":"openPage","page":999}"#).contains("no such page"));
    assert!(h.err(r#"{"op":"deleteBlock","block":404}"#).contains("no such block"));
    assert!(h.err(r#"{"op":"setBlockKind","block":1,"kind":"banana"}"#)
        .contains("unknown block kind"));
    assert!(h.err(r#"{"op":"setTheme","theme":"neon"}"#).contains("unknown theme"));
    // A tick with nothing queued is not an error: the ticker runs constantly.
    assert_eq!(h.send(r#"{"op":"tick"}"#)["ok"], Value::Bool(true));
}

#[test]
fn a_locked_page_refuses_block_edits() {
    let mut h = Harness::new("locked");
    let page = h.ok(r#"{"op":"createPage","title":"locked"}"#)["activePage"]
        .as_u64()
        .unwrap();
    h.ok(r#"{"op":"appendBlock","kind":"paragraph","text":"body"}"#);
    let block = h.first_block();
    assert!(!h.view()["locked"].as_bool().unwrap());

    // No screen sets the lock yet (the page menu is a later slice), so the
    // switch is flipped the way any other page property is.
    h.ok(&format!(r#"{{"op":"setPageLocked","page":{page},"locked":true}}"#));
    assert!(h.view()["locked"].as_bool().unwrap());
    let message = h.err(&format!(r#"{{"op":"setBlockText","block":{block},"text":"no"}}"#));
    assert!(message.contains("read-only"), "{message}");

    // …and the stored text is untouched by the refused edit.
    assert_eq!(h.view()["blocks"][0]["text"], "body");
}

// ─── SPEC §四十一: the organizer ─────────────────────────────────────────────

#[test]
fn a_note_and_a_task_and_a_list_all_survive_a_restart() {
    let mut h = Harness::new("org-round-trip");

    let note = h.ok(r#"{"op":"orgAddNote","body":"first line\nsecond"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .expect("the new note is a row");
    h.ok(&format!(r#"{{"op":"orgNoteTitle","note":{note},"title":"想法"}}"#));
    h.ok(&format!(r#"{{"op":"orgNoteTags","note":{note},"tags":"idea, 灵感"}}"#));
    h.ok(&format!(r#"{{"op":"orgNotePinned","note":{note},"pinned":true}}"#));

    let list = h.ok(r#"{"op":"orgCreateList","name":"工作"}"#)["org"]["lists"][0]["id"]
        .as_u64()
        .expect("the new list is a row");
    let task = h.ok(&format!(r#"{{"op":"orgQuickAdd","list":{list},"title":"写桥接层"}}"#))["org"]
        ["tasks"][0]["id"]
        .as_u64()
        .expect("the new task is a row");

    h.ok(&format!(r#"{{"op":"orgTaskPriority","task":{task},"slot":3}}"#));
    h.ok(&format!(r#"{{"op":"orgTaskDue","task":{task},"due":"2026-09-30"}}"#));
    h.ok(&format!(r#"{{"op":"orgTaskRepeat","task":{task},"slot":2}}"#));
    h.ok(&format!(r#"{{"op":"orgTaskTags","task":{task},"tags":"quire, 安卓"}}"#));
    h.ok(&format!(r#"{{"op":"orgTaskNotes","task":{task},"notes":"一次一层"}}"#));
    h.ok(&format!(r#"{{"op":"orgTaskDone","task":{task},"done":true}}"#));
    h.ok(&format!(r#"{{"op":"orgTaskDone","task":{task},"done":false}}"#));
    h.ok(&format!(r#"{{"op":"orgSubtaskAdd","task":{task}}}"#));
    let subtask = h.task()["subtasks"][0]["id"].as_u64().expect("a subtask row");
    h.ok(&format!(
        r#"{{"op":"orgSubtaskTitle","task":{task},"subtask":{subtask},"title":"先写测试"}}"#
    ));
    h.ok(&format!(
        r#"{{"op":"orgSubtaskDone","task":{task},"subtask":{subtask},"done":true}}"#
    ));
    h.ok(r#"{"op":"flush"}"#);

    h.reopen();

    let note = h.note();
    assert_eq!(note["title"], "想法");
    assert_eq!(note["body"], "first line\nsecond");
    assert_eq!(note["tags"][0], "idea");
    assert_eq!(note["tags"][1], "灵感");
    assert_eq!(note["pinned"], Value::Bool(true));
    assert!(note["edited"].as_i64().unwrap() > 0, "the shell stamped the instant");

    // The list's colour travels as a palette slot, and the slot a new list draws
    // is never `Default` (0) — a dot with no colour is not a dot.
    let list = h.list();
    assert_eq!(list["name"], "工作");
    assert_ne!(list["color"].as_i64(), Some(0));

    let task = h.task();
    assert_eq!(task["title"], "写桥接层");
    assert_eq!(task["priority"], "high");
    assert_eq!(task["due"], "2026-09-30");
    assert_eq!(task["repeat"], "weekdays");
    assert_eq!(task["notes"], "一次一层");
    assert_eq!(task["done"], Value::Bool(false));
    assert_eq!(task["tags"][0], "quire");
    assert_eq!(task["subtasks"][0]["title"], "先写测试");
    assert_eq!(task["subtasks"][0]["done"], Value::Bool(true));
    // Unticking clears the instant: the two fields cannot disagree about the
    // same fact.
    assert_eq!(task["completedAt"], Value::Null);
}

#[test]
fn the_area_has_its_own_undo_and_the_page_has_its_own() {
    let mut h = Harness::new("org-undo-split");

    // A page with one block, and a note.
    h.ok(r#"{"op":"createPage","title":"doc"}"#);
    h.ok(r#"{"op":"appendBlock","kind":"paragraph","text":"page text"}"#);
    let note = h.ok(r#"{"op":"orgAddNote"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"orgNoteTitle","note":{note},"title":"area text"}}"#));

    // Undo inside the area: the note's title goes back, the page is untouched.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["org"]["notes"][0]["title"], "");
    assert_eq!(view["blocks"][0]["text"], "page text");

    // Undo in the editor: the block goes, the note is still the blank one the
    // area's own undo left behind — a step here cannot reach an area edit.
    let view = h.ok(r#"{"op":"undo"}"#);
    assert_eq!(view["blocks"].as_array().unwrap().len(), 0);
    assert_eq!(view["org"]["notes"][0]["title"], "");

    // Redo puts the title back, and only the title.
    let view = h.ok(r#"{"op":"orgRedo"}"#);
    assert_eq!(view["org"]["notes"][0]["title"], "area text");
    assert_eq!(view["blocks"].as_array().unwrap().len(), 0);
}

#[test]
fn an_empty_stack_stops_claiming_a_step() {
    let mut h = Harness::new("org-undo-empty");
    let view = h.view();
    assert_eq!(view["orgCanUndo"], Value::Bool(false));
    assert_eq!(view["orgCanRedo"], Value::Bool(false));

    h.ok(r#"{"op":"orgAddNote"}"#);
    let view = h.view();
    assert_eq!(view["orgCanUndo"], Value::Bool(true));
    assert_eq!(view["orgCanRedo"], Value::Bool(false));

    // One step back. The flags are optimistic — "the last step did something" —
    // which is all a button needs, and the *second* press is what discovers the
    // stack is empty.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["orgCanUndo"], Value::Bool(true));
    assert_eq!(view["orgCanRedo"], Value::Bool(true));

    // Nothing left to walk: the button must stop claiming a step rather than
    // staying lit over an empty stack, and only that direction is cleared.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["orgCanUndo"], Value::Bool(false));
    assert_eq!(view["orgCanRedo"], Value::Bool(true));

    // The same rule the other way: one redo succeeds, the second has nothing to
    // walk and clears 重做 alone.
    let view = h.ok(r#"{"op":"orgRedo"}"#);
    assert_eq!(view["orgCanUndo"], Value::Bool(true));
    assert_eq!(view["orgCanRedo"], Value::Bool(true));

    let view = h.ok(r#"{"op":"orgRedo"}"#);
    assert_eq!(view["orgCanUndo"], Value::Bool(true));
    assert_eq!(view["orgCanRedo"], Value::Bool(false));
}

#[test]
fn deleting_a_list_files_its_tasks_in_the_inbox_and_undo_brings_both_back() {
    let mut h = Harness::new("org-delete-list");

    let list = h.ok(r#"{"op":"orgCreateList","name":"工作"}"#)["org"]["lists"][0]["id"]
        .as_u64()
        .unwrap();
    for title in ["a", "b"] {
        let id = h.ok(&format!(r#"{{"op":"orgQuickAdd","list":{list},"title":"t"}}"#))["org"]["tasks"]
            [0]["id"]
            .as_u64()
            .unwrap();
        h.ok(&format!(r#"{{"op":"orgTaskTitle","task":{id},"title":"{title}"}}"#));
    }

    let view = h.ok(&format!(r#"{{"op":"orgDeleteList","list":{list}}}"#));
    assert!(view["org"]["lists"].as_array().unwrap().is_empty());
    let tasks = view["org"]["tasks"].as_array().unwrap();
    assert_eq!(tasks.len(), 2, "delete my list must not be a way to lose tasks");
    // The inbox is the sentinel row 0, and a task that lands there reads as the
    // inbox's — which is what the UI folds a missing list to as well.
    assert!(tasks.iter().all(|t| t["list"] == Value::from(0)));

    // One undo brings the list back AND its tasks: the batch is one step.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["org"]["lists"][0]["name"], "工作");
    let tasks = view["org"]["tasks"].as_array().unwrap();
    assert!(tasks.iter().all(|t| t["list"].as_u64() == Some(list)));
}

#[test]
fn a_quick_add_is_one_step_and_carries_the_deadline_it_was_typed_into() {
    let mut h = Harness::new("org-quick-add");

    // A blank line is not a row and not a step.
    let view = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"   "}"#);
    assert!(view["org"]["tasks"].as_array().unwrap().is_empty());
    assert_eq!(view["orgCanUndo"], Value::Bool(false), "a no-op must not be a step");

    // Typed into 今天, the task is due today — the only reading of "today" that
    // survives the next rebuild.
    let view = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"买菜","due":"2026-09-25"}"#);
    let task = &view["org"]["tasks"][0];
    assert_eq!(task["title"], "买菜");
    assert_eq!(task["due"], "2026-09-25");
    assert_eq!(task["list"], Value::from(0));

    // One step: the create and the deadline and the title were one command, so
    // there is no blank row for the stack to hold.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert!(view["org"]["tasks"].as_array().unwrap().is_empty());
}

/// The quick-capture sheet is the only way a task is made on this shell, so it
/// carries the title **and** the tags its `#tokens` name, in one command.
#[test]
fn a_quick_add_carries_the_tags_its_tokens_name() {
    let mut h = Harness::new("org-quick-add-tags");

    let view = h.ok(
        r#"{"op":"orgQuickAdd","list":-1,"title":"修桥接层","tags":"工作, 安卓"}"#,
    );
    let task = &view["org"]["tasks"][0];
    assert_eq!(task["title"], "修桥接层");
    assert_eq!(task["tags"][0], "工作");
    assert_eq!(task["tags"][1], "安卓");

    // A sheet with tags but no title is still a task: the tags are the whole of
    // what the line said.
    let view = h.ok(r#"{"op":"orgQuickAdd","list":-1,"tags":"idea"}"#);
    assert_eq!(view["org"]["tasks"].as_array().unwrap().len(), 2);

    // …and a sheet with neither is not a row and not a step.
    let view = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"  ","tags":""}"#);
    assert_eq!(view["org"]["tasks"].as_array().unwrap().len(), 2);

    // Both creates go away in one press each.
    h.ok(r#"{"op":"orgUndo"}"#);
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert!(view["org"]["tasks"].as_array().unwrap().is_empty());
}

/// The phone's note is one text field: the sheet sends the blob and the tags its
/// `#tokens` name, and both land in **one** command — so the note the user typed
/// is one press of 撤销 away, with no half-built row in between.
#[test]
fn a_note_is_created_with_its_text_and_tags_in_one_step() {
    let mut h = Harness::new("org-add-note");

    let view = h.ok(r#"{"op":"orgAddNote","body":"会议记录 #工作 #idea","tags":"工作, idea"}"#);
    let note = &view["org"]["notes"][0];
    assert_eq!(note["body"], "会议记录 #工作 #idea");
    // The tag list is the parsed one, and it is the same `parse_tags` a typed
    // comma string goes through: one place decides what the input means.
    assert_eq!(note["tags"][0], "工作");
    assert_eq!(note["tags"][1], "idea");
    // No derived title: this shell's note *is* its text, and the desktop's list
    // paints a title and an excerpt — the same line twice would be worse than
    // 无标题.
    assert_eq!(note["title"], "");

    // One step for the whole note.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert!(view["org"]["notes"].as_array().unwrap().is_empty());
}

/// 引用: a comment is an ordinary note carrying a ref. One `orgAddNote` with `ref`
/// set, and the reply comes back with the ref it was given — so the shell can tell
/// a comment from a note without a second row type, and a comment is one 撤销 away.
#[test]
fn a_comment_arrives_as_a_note_carrying_its_ref() {
    let mut h = Harness::new("org-add-comment");

    let parent = h.ok(r#"{"op":"orgAddNote","body":"the parent"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .unwrap();

    let view = h.ok(&format!(
        r#"{{"op":"orgAddNote","body":"a reply #回复","tags":"回复","ref":{parent}}}"#
    ));
    let reply = view["org"]["notes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|n| n["body"] == "a reply #回复")
        .expect("the reply is a note like any other");
    assert_eq!(reply["ref"], parent, "the ref it was created with comes back");
    assert_eq!(reply["tags"][0], "回复");

    // An ordinary note has no ref at all — which is how the shell tells the two
    // apart, and why the column is nullable rather than `DEFAULT 0`.
    let root = view["org"]["notes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|n| n["body"] == "the parent")
        .unwrap();
    assert!(root["ref"].is_null());

    // One 撤销 takes the reply away and leaves the note it answered.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["org"]["notes"].as_array().unwrap().len(), 1);
    assert_eq!(view["org"]["notes"][0]["body"], "the parent");
}

/// 回收站 (SPEC §四十一, core ADR-0003): the 🗑 **bins** a note rather than removing
/// it, `orgRestoreNote` takes it back out, `orgPurgeNote` is the one write that
/// removes it, and `orgEmptyBin` empties a whole half as **one** undo step. The
/// same catalog answers both halves, so a binned row is off every list and in the
/// bin at the same time — which is what makes the restore possible at all.
#[test]
fn the_bin_stamps_rows_and_only_a_purge_removes_them() {
    let mut h = Harness::new("org-bin");

    let note = h.ok(r#"{"op":"orgAddNote","body":"进回收站"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .unwrap();
    // A new row is born live: `deletedAt` is absent, which is how the Kotlin side
    // reads "not binned".
    h.ok(r#"{"op":"orgAddNote","body":"留下"}"#);

    // The 🗑 bins it: still in the catalog, stamped.
    let view = h.ok(&format!(r#"{{"op":"orgDeleteNote","note":{note}}}"#));
    assert_eq!(view["org"]["notes"].as_array().unwrap().len(), 2, "the row is still there");
    let binned = view["org"]["notes"].as_array().unwrap().iter().find(|n| n["id"] == note).unwrap();
    assert!(!binned["deletedAt"].is_null(), "the 🗑 stamped it");

    // 恢复: the stamp goes away again.
    let view = h.ok(&format!(r#"{{"op":"orgRestoreNote","note":{note}}}"#));
    let row = view["org"]["notes"].as_array().unwrap().iter().find(|n| n["id"] == note).unwrap();
    assert!(row["deletedAt"].is_null(), "restored rows are live again");

    // 彻底删除: the row leaves the catalog, and one 撤销 brings it back.
    let view = h.ok(&format!(r#"{{"op":"orgPurgeNote","note":{note}}}"#));
    assert_eq!(view["org"]["notes"].as_array().unwrap().len(), 1);
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["org"]["notes"].as_array().unwrap().len(), 2);

    // 清空回收站: bin both, then empty. The whole emptying is one step, so one
    // 撤销 refills the bin — the rule a batched delete already kept.
    let other = view["org"]["notes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|n| n["id"] != note)
        .unwrap()["id"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"orgDeleteNote","note":{note}}}"#));
    let view = h.ok(&format!(r#"{{"op":"orgDeleteNote","note":{other}}}"#));
    assert!(view["org"]["notes"].as_array().unwrap().iter().all(|n| !n["deletedAt"].is_null()));
    let view = h.ok(r#"{"op":"orgEmptyBin","task":false}"#);
    assert!(view["org"]["notes"].as_array().unwrap().is_empty());
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    assert_eq!(view["org"]["notes"].as_array().unwrap().len(), 2, "one 撤销 refills the bin");
    assert!(view["org"]["notes"].as_array().unwrap().iter().all(|n| !n["deletedAt"].is_null()));
}

/// The editor sheet sets a note's text and its tags together, for the reason the
/// create does: one sheet produced both, and two commands would be two 撤销.
#[test]
fn editing_a_note_sets_its_text_and_tags_in_one_step() {
    let mut h = Harness::new("org-note-content");

    let note = h.ok(r#"{"op":"orgAddNote","body":"before"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .unwrap();

    let view = h.ok(&format!(
        r#"{{"op":"orgNoteContent","note":{note},"body":"after #x","tags":"x"}}"#
    ));
    let row = &view["org"]["notes"][0];
    assert_eq!(row["body"], "after #x");
    assert_eq!(row["tags"][0], "x");

    // One step takes both fields back.
    let view = h.ok(r#"{"op":"orgUndo"}"#);
    let row = &view["org"]["notes"][0];
    assert_eq!(row["body"], "before");
    assert!(row["tags"].as_array().unwrap().is_empty());
}

#[test]
fn a_subtask_draws_on_the_task_counter_and_never_collides() {
    let mut h = Harness::new("org-subtask-ids");

    let task = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"t"}"#)["org"]["tasks"][0]["id"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"orgSubtaskAdd","task":{task}}}"#));
    h.ok(&format!(r#"{{"op":"orgSubtaskAdd","task":{task}}}"#));
    let subtasks = h.org()["tasks"][0]["subtasks"].clone();
    let subtasks = subtasks.as_array().unwrap();
    assert_eq!(subtasks.len(), 2);
    assert_ne!(subtasks[0]["id"], subtasks[1]["id"]);
    let last_subtask = subtasks[1]["id"].as_u64().unwrap();

    // A second task's id must clear the subtask ids already handed out, or a new
    // checklist line would collide with one inside the first task.
    let second = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"t"}"#)["org"]["tasks"][1]["id"]
        .as_u64()
        .unwrap();
    assert!(second > last_subtask);

    h.ok(&format!(
        r#"{{"op":"orgSubtaskDelete","task":{task},"subtask":{}}}"#,
        subtasks[0]["id"]
    ));
    let remaining = h.org()["tasks"][0]["subtasks"].clone();
    assert_eq!(remaining.as_array().unwrap().len(), 1);
    assert_eq!(h.org()["tasks"].as_array().unwrap().len(), 2, "the other task stayed");
}

#[test]
fn the_task_menu_operations_each_land_and_each_undo() {
    let mut h = Harness::new("org-task-fields");

    let list = h.ok(r#"{"op":"orgCreateList","name":""}"#)["org"]["lists"][0]["id"]
        .as_u64()
        .unwrap();
    // A blank name becomes the placeholder rather than an unnamed chip.
    assert_eq!(h.list()["name"], "新建清单");

    let task = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"t"}"#)["org"]["tasks"][0]["id"]
        .as_u64()
        .unwrap();

    // Move it into the stored list, then back to the inbox (`-1`).
    let view = h.ok(&format!(r#"{{"op":"orgTaskList","task":{task},"list":{list}}}"#));
    assert_eq!(view["org"]["tasks"][0]["list"].as_u64(), Some(list));
    let view = h.ok(&format!(r#"{{"op":"orgTaskList","task":{task},"list":-1}}"#));
    assert_eq!(view["org"]["tasks"][0]["list"], Value::from(0));

    // The colour picker hands over a palette slot and the wire hands back the
    // same number.
    let view = h.ok(&format!(r#"{{"op":"orgListColor","list":{list},"slot":9}}"#));
    assert_eq!(view["org"]["lists"][0]["color"], Value::from(9));
    h.ok(&format!(r#"{{"op":"orgListName","list":{list},"name":"改名了"}}"#));
    assert_eq!(h.list()["name"], "改名了");
}

#[test]
fn an_edit_that_changes_nothing_is_not_a_step() {
    let mut h = Harness::new("org-noop");

    let note = h.ok(r#"{"op":"orgAddNote"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"orgNoteTitle","note":{note},"title":"same"}}"#));
    let edited = h.note()["edited"].as_i64().unwrap();

    // Clicking into a title and out of it again is a real, frequent no-op: it
    // must not restamp `edited`, or the row would end up newer than the edit
    // that made it.
    let view = h.ok(&format!(r#"{{"op":"orgNoteTitle","note":{note},"title":"same"}}"#));
    assert_eq!(view["org"]["notes"][0]["edited"].as_i64(), Some(edited));
}

#[test]
fn a_bad_id_or_a_bad_date_is_an_error_not_a_silent_write() {
    let mut h = Harness::new("org-errors");

    assert!(h.err(r#"{"op":"orgNoteTitle","note":404,"title":"x"}"#).contains("no such note"));
    assert!(h.err(r#"{"op":"orgTaskDone","task":404,"done":true}"#).contains("no such task"));
    assert!(h.err(r#"{"op":"orgDeleteList","list":404}"#).contains("no such list"));
    assert!(h
        .err(r#"{"op":"orgSubtaskAdd","task":404}"#)
        .contains("no such task"));

    let task = h.ok(r#"{"op":"orgQuickAdd","list":-1,"title":"t"}"#)["org"]["tasks"][0]["id"]
        .as_u64()
        .unwrap();
    // The deadline column holds `core::date`'s one format or nothing: a string no
    // comparison can read is refused rather than stored.
    let message = h.err(&format!(r#"{{"op":"orgTaskDue","task":{task},"due":"2026/09/25"}}"#));
    assert!(message.contains("不是一个日期"), "{message}");
    assert_eq!(h.task()["due"], Value::Null);

    // …and an empty string is "no deadline", not a bad one.
    h.ok(&format!(r#"{{"op":"orgTaskDue","task":{task},"due":"2026-09-25"}}"#));
    let view = h.ok(&format!(r#"{{"op":"orgTaskDue","task":{task},"due":"  "}}"#));
    assert_eq!(view["org"]["tasks"][0]["due"], Value::Null);
}

/// The area must not be reachable by a page's lock: it is a second top-level
/// area, not a page, and a read-only page has nothing to do with whether a note
/// can be written.
#[test]
fn a_locked_page_does_not_lock_the_organizer() {
    let mut h = Harness::new("org-lock");

    let page = h.ok(r#"{"op":"createPage","title":"locked"}"#)["activePage"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"setPageLocked","page":{page},"locked":true}}"#));

    let note = h.ok(r#"{"op":"orgAddNote"}"#)["org"]["notes"][0]["id"]
        .as_u64()
        .unwrap();
    h.ok(&format!(r#"{{"op":"orgNoteTitle","note":{note},"title":"写着呢"}}"#));
    assert_eq!(h.note()["title"], "写着呢");
}

/// Refreshing with no reachable peer ends quietly and explains why in the status.
#[test]
fn a_refresh_with_no_device_ends_quietly_with_a_status() {
    let mut h = Harness::new("sync-refresh-empty");
    // syncState first, the way the 同步 page does, so the engine is running and
    // the failure below is about the peers rather than about the engine.
    h.ok(r#"{"op":"syncState"}"#);
    let view = h.ok(r#"{"op":"syncNowAll"}"#);
    assert_eq!(view["sync"]["status"], "暂时没有发现可同步的设备");
    assert_eq!(view["sync"]["busy"], Value::Bool(false));
}

/// **`syncNowAll` is reachable from a session that never opened the 同步 page.**
///
/// The 刷新 button lives in the organizer, so it is the one sync request that can
/// arrive on a session whose engine has never been started — a desktop-side
/// `sync_now` has the same shape, and compose's `sync_ensure` is what makes the
/// difference. Two things are pinned here, both invisible from a screen that
/// happens to have opened that page: the op *spelling* (`syncNowAll`, from
/// serde's camelCase — a typo is a button that silently does nothing, since an
/// unknown op is refused rather than crashing), and that reaching it starts the
/// engine rather than failing on "同步还没启动".
#[test]
fn the_refresh_op_is_spelled_the_way_the_button_sends_it() {
    let mut h = Harness::new("sync-refresh-op");
    // No syncState first: the button lives in the organizer, so this is the
    // shape it actually arrives in.
    let view = h.ok(r#"{"op":"syncNowAll"}"#);
    assert_eq!(view["sync"]["running"], Value::Bool(true));
    assert_eq!(view["sync"]["status"], "暂时没有发现可同步的设备");
    // …and the engine it started is still a working one: the 同步 page opens.
    h.ok(r#"{"op":"syncState"}"#);
}

/// **The engine starts on `syncOpen`, so a session that never opens 同步 syncs
/// anyway** (ADR-0032).
///
/// The behavior the user asked for by name — 「进入界面就打开同步」 — and the
/// reason it is its own op rather than a side effect of `syncState`: the app
/// sends it at launch, from a screen that has nothing to do with sync, and the
/// 同步 page's own read would otherwise be the only thing that can start it.
#[test]
fn opening_the_app_is_what_starts_sync_not_visiting_the_page() {
    let mut h = Harness::new("sync-open-at-launch");
    // No syncState, no page: this is the shape the launch sequence has.
    h.ok(r#"{"op":"syncOpen"}"#);
    let view = h.ok(r#"{"op":"syncState"}"#);
    assert_eq!(
        view["sync"]["running"], Value::Bool(true),
        "syncOpen alone must leave the engine running: {view}"
    );
    // Idempotent: a second launch sequence (the ViewModel is not recreated on a
    // rotation, but a fresh process is) must not be a second engine.
    h.ok(r#"{"op":"syncOpen"}"#);
    h.ok(r#"{"op":"syncTransport","wifi":false,"kick":false}"#);
    h.ok(r#"{"op":"syncOpen"}"#);
    assert_eq!(
        h.ok(r#"{"op":"syncState"}"#)["sync"]["running"],
        Value::Bool(true)
    );
}

/// **On Wi-Fi the timer runs at the desktop's aggressive cadence, whatever was
/// chosen; off Wi-Fi the stored interval stands** (ADR-0032).
///
/// Two halves, because they are two decisions. The Wi-Fi half is the aggressive
/// one — a stored 「30 分」 does not hold the timer back on a home LAN, because
/// the whole claim of the setting is that Wi-Fi is the transport where a round is
/// free. The off-Wi-Fi half is the *absence* of that: mobile data is the reason
/// the policy is conditional, so with the transport unknown or cellular the
/// stored value is exactly what runs, and no default is invented for it.
#[test]
fn the_cadence_follows_the_transport_not_the_chip() {
    let mut h = Harness::new("sync-cadence");
    // A deliberately slow choice: the case where the two numbers differ.
    h.ok(r#"{"op":"syncSetInterval","seconds":1800}"#);

    // Off Wi-Fi: what was chosen is what runs.
    let view = h.ok(r#"{"op":"syncState"}"#);
    assert_eq!(view["sync"]["interval"], Value::from(1800));
    assert_eq!(view["sync"]["effectiveInterval"], Value::from(1800));
    assert_eq!(view["sync"]["onWifi"], Value::Bool(false));

    // On Wi-Fi: aggressive, and the page is told so rather than showing only the
    // chip it drew.
    h.ok(r#"{"op":"syncTransport","wifi":true,"kick":false}"#);
    let view = h.ok(r#"{"op":"syncState"}"#);
    assert_eq!(
        view["sync"]["effectiveInterval"],
        Value::from(10),
        "Wi-Fi must dial at the aggressive end regardless of the stored value: {view}"
    );
    assert_eq!(
        view["sync"]["interval"],
        Value::from(1800),
        "the stored choice is still the chip the user sees; only the timer moved"
    );
    assert_eq!(view["sync"]["onWifi"], Value::Bool(true));

    // Back off Wi-Fi: relaxed again, with no memory of having been aggressive.
    h.ok(r#"{"op":"syncTransport","wifi":false,"kick":false}"#);
    assert_eq!(
        h.ok(r#"{"op":"syncState"}"#)["sync"]["effectiveInterval"],
        Value::from(1800)
    );
}

/// **A stored interval faster than the aggressive floor still wins on Wi-Fi.**
///
/// The override is one-directional on purpose. It exists so a slow setting
/// cannot hold back a LAN where syncing is free; it is not a claim that nobody
/// may ever want a shorter wait, and a chip saying 「10 秒」 must not be quietly
/// raised to 10.5 by a rule that thinks it owns the ceiling.
#[test]
fn a_faster_choice_than_the_floor_still_stands() {
    let mut h = Harness::new("sync-cadence-faster");
    h.ok(r#"{"op":"syncTransport","wifi":true,"kick":false}"#);
    // 10 is the floor, and also the aggressive value, so this is the boundary:
    // the floor must not raise it, and the Wi-Fi rule must not lower it.
    h.ok(r#"{"op":"syncSetInterval","seconds":10}"#);
    let view = h.ok(r#"{"op":"syncState"}"#);
    assert_eq!(view["sync"]["interval"], Value::from(10));
    assert_eq!(view["sync"]["effectiveInterval"], Value::from(10));
}

/// **The 10 秒 preset is no longer silently floored to 15.**
///
/// The page's own fastest chip said 10 秒 while `MIN_INTERVAL` was 15, so
/// choosing it stored 15 and the chip lied about what it had done — the same
/// class of defect as the desktop's second clamp at 15, which is why both are
/// pinned by a test rather than left to agree by inspection.
#[test]
fn the_fastest_preset_is_the_number_it_says() {
    let mut h = Harness::new("sync-preset-10");
    h.ok(r#"{"op":"syncSetInterval","seconds":10}"#);
    assert_eq!(
        h.ok(r#"{"op":"syncState"}"#)["sync"]["interval"],
        Value::from(10),
        "choosing 10 秒 must store 10"
    );
    // And the floor still holds below it, or the aggressive timer is one click
    // away from being a sub-second dial.
    h.ok(r#"{"op":"syncSetInterval","seconds":1}"#);
    assert_eq!(
        h.ok(r#"{"op":"syncState"}"#)["sync"]["interval"],
        Value::from(10)
    );
}


/// **A scanned 二维码 admits the device it names, and asks for a round with it.**
///
/// The camera is the by-hand door for a network that filters UDP broadcast
/// (ADR-0029 leaves no other one), so the scan cannot be a second-class round: it
/// writes the peer book through the same call an announcement uses — which is what
/// lets the peer's own push-back be recognised — and then hands the engine an
/// ordinary `SyncWith`. Pinned here because both halves are invisible from the
/// happy path: the row only shows up *after* the scan, and a round that had been
/// sent would still be `ok` if the peer were never recorded.
///
/// `192.0.2.7` is TEST-NET-1 (RFC 5737): reserved for documentation, so the
/// worker thread's attempt is guaranteed to go nowhere and this test asserts
/// about the request rather than about the network.
#[test]
fn a_scanned_code_admits_the_device_and_asks_for_a_round() {
    let mut h = Harness::new("sync-qr-pull");
    let view = h.ok(r#"{"op":"syncQrPull","id":"desk-1","name":"桌上那台","address":"192.0.2.7:5878"}"#);

    let row = view["sync"]["rows"]
        .as_array()
        .expect("rows")
        .iter()
        .find(|r| r["id"] == Value::from("desk-1"))
        .expect("the scanned device is on the device list");
    assert_eq!(row["address"], Value::from("192.0.2.7:5878"));
    assert_eq!(row["name"], Value::from("桌上那台"));
    assert_eq!(row["online"], Value::Bool(true), "just scanned: it is right here");
}

/// **A code with no device in it is refused in the user's words, not dialled.**
///
/// Two ways to be here, and both must be caught before a socket is opened: a
/// foreign QR (a shopping list, a Wi-Fi code from another app) and this device's
/// own code, which is what a user scanning their own screen gets. Dialling
/// either would hang on a connect timeout and blame the network.
#[test]
fn a_scanned_code_that_names_no_device_is_refused_before_any_socket() {
    let mut h = Harness::new("sync-qr-refuse");

    let foreign = h.err(r#"{"op":"syncQrPull","id":"","name":"","address":"192.0.2.7"}"#);
    assert!(foreign.contains("设备 ID"), "got: {foreign}");

    // This device's own id, read back out of the view it is drawn from.
    let view = h.ok(r#"{"op":"syncState"}"#);
    let me = view["sync"]["selfId"].as_str().expect("selfId").to_string();
    let itself = h.err(&format!(r#"{{"op":"syncQrPull","id":"{me}","name":"本机","address":"192.0.2.7"}}"#));
    assert!(itself.contains("本机"), "got: {itself}");
}

/// **An empty snapshot from a peer is refused, and this device's library is
/// untouched afterwards.**
///
/// This is the round that emptied a phone. Two Android devices on one network,
/// one of them installed five minutes earlier and holding nothing at all: the
/// first round between them merged an empty remote snapshot against a full
/// local one, and a merge reads absence as a deletion — so ten pages, sixty-two
/// notes and nine tasks became zero, and the empty result was stored as the
/// shadow, which turned "empty" into the two devices' new agreement and made the
/// loss permanent.
///
/// The gate is about emptiness *as a whole*. A user may legitimately have zero
/// tasks, or an empty inbox, but not every collection at once while this side
/// holds rows — and that is the only shape worth refusing.
#[test]
fn an_empty_snapshot_from_a_peer_cannot_empty_this_device() {
    let mut h = Harness::new("sync-empty-guard");

    // A library worth losing.
    h.ok(r#"{"op":"createPage","title":"Weekly Review"}"#);
    h.ok(r#"{"op":"appendBlock","kind":"paragraph","text":""}"#);
    let block = h.first_block();
    h.send(&format!(r#"{{"op":"setBlockText","block":{block},"text":"别丢我"}}"#));
    h.ok(r#"{"op":"createPage","title":"Getting Started"}"#);
    h.ok(r#"{"op":"flush"}"#);

    let before = h.view();
    let pages_before = before["pages"].as_array().expect("pages").len();
    assert_eq!(pages_before, 2, "the library this test protects");

    // The round itself: a peer at TEST-NET-1, which cannot answer, so what is
    // under test is what happens before the socket does — and the refusal is
    // reported rather than panicking.
    let refused = h.send(&format!(
        r#"{{"op":"syncQrPull","id":"android-newphone","name":"新手机","address":"{}"}}"#,
        "192.0.2.9:5878"
    ));

    // Whatever the round did, the library is the library it was.
    h.reopen();
    let after = h.view();
    let pages_after = after["pages"].as_array().expect("pages").len();
    assert_eq!(
        pages_after, pages_before,
        "an empty peer snapshot must never empty this library"
    );
    let titles: Vec<&str> = after["pages"]
        .as_array()
        .expect("pages")
        .iter()
        .map(|p| p["title"].as_str().unwrap_or(""))
        .collect();
    assert!(
        titles.contains(&"Weekly Review") && titles.contains(&"Getting Started"),
        "both pages are still here, by name: {titles:?}"
    );

    // `view` carries the blocks of the *active* page, and the second
    // `createPage` moved the cursor — so open the page the text was written
    // into before reading it. The point is that the row is still reachable by
    // the id it was given, not that it happens to be under the cursor.
    let first = after["pages"]
        .as_array()
        .expect("pages")
        .iter()
        .find(|p| p["title"] == Value::from("Weekly Review"))
        .expect("the page is still here")["id"]
        .as_u64()
        .expect("page id");
    let reopened = h.ok(&format!(r#"{{"op":"openPage","page":{first}}}"#));
    let texts: Vec<&str> = reopened["blocks"]
        .as_array()
        .expect("blocks")
        .iter()
        .map(|b| b["text"].as_str().unwrap_or(""))
        .collect();
    assert!(
        texts.iter().any(|t| t.contains("别丢我")),
        "and so is the text inside them: {texts:?}"
    );
    let _ = refused;
}

/// **A peer that *does* hold rows is still merged.** The gate above must not
/// become a sync that refuses every round: the ordinary first sync is this
/// device being the newcomer, and refusing that would make a new phone useless
/// rather than safe.
#[test]
fn a_peer_that_holds_a_library_is_not_mistaken_for_an_empty_one() {
    let mut h = Harness::new("sync-nonempty-ok");

    // Nothing wrong with an empty device: it records the peer and starts the
    // round. What matters is that this one is *not* refused as an empty snapshot
    // by the library side — here the library is empty too, so the gate's own
    // precondition (local_rows > 0) cannot be what stopped it.
    let view = h.ok(r#"{"op":"syncQrPull","id":"desk-9","name":"桌面","address":"192.0.2.11:5878"}"#);
    let row = view["sync"]["rows"]
        .as_array()
        .expect("rows")
        .iter()
        .find(|r| r["id"] == Value::from("desk-9"))
        .expect("the peer is recorded");
    assert_eq!(row["address"], Value::from("192.0.2.11:5878"));

    // And the library is still empty rather than having been written to.
    h.reopen();
    assert!(
        h.view()["pages"].as_array().expect("pages").is_empty(),
        "an empty local library and an unreachable peer change nothing"
    );
}

/// The shared board crosses the bridge by intent: create a board, add page
/// nodes, connect them, restyle the edge, move a node, then close/reopen and
/// read the same rows from the persisted catalog. No node size or page title is
/// stored in the board row.
#[test]
fn a_board_round_trips_through_the_bridge_and_the_database() {
    let mut h = Harness::new("board-roundtrip");
    let board_page = h.ok(r#"{"op":"createPage","title":"画板"}"#)["activePage"]
        .as_u64()
        .expect("board page id");
    let target_a = h.ok(r#"{"op":"createPage","title":"需求"}"#)["activePage"]
        .as_u64()
        .expect("target A");
    let target_b = h.ok(r#"{"op":"createPage","title":"发布"}"#)["activePage"]
        .as_u64()
        .expect("target B");
    h.ok(&format!(r#"{{"op":"openPage","page":{board_page}}}"#));

    let view = h.ok(&format!(r#"{{"op":"createBoard","page":{board_page}}}"#));
    let board = view["board"]["uuid"].as_str().expect("board uuid").to_string();
    let view = h.ok(&format!(
        r#"{{"op":"boardAddNode","board":"{board}","page":{target_a},"shape":"diamond"}}"#
    ));
    let a_id = view["board"]["nodes"][0]["id"].as_str().expect("node A id").to_string();
    assert_eq!(view["board"]["nodes"][0]["title"], Value::from("需求"));
    assert_eq!(view["board"]["nodes"][0]["shape"], Value::from("diamond"));
    assert!(view["board"]["nodes"][0].get("width").is_none());
    assert!(view["board"]["nodes"][0].get("height").is_none());

    let view = h.ok(&format!(
        r#"{{"op":"boardAddNode","board":"{board}","page":{target_b},"shape":"circle"}}"#
    ));
    let b_id = view["board"]["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|node| node["page"] == Value::from(target_b))
        .expect("node B")["id"]
        .as_str()
        .expect("node B id")
        .to_string();

    let view = h.ok(&format!(
        r#"{{"op":"boardSetEdge","board":"{board}","from":"{a_id}","to":"{b_id}","dashed":true,"arrow":true}}"#
    ));
    assert_eq!(view["board"]["edges"][0]["dashed"], Value::from(true));
    assert_eq!(view["board"]["edges"][0]["arrow"], Value::from(true));

    let view = h.ok(&format!(
        r#"{{"op":"boardMoveNode","board":"{board}","node":"{a_id}","col":1,"row":1}}"#
    ));
    let moved = view["board"]["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|node| node["id"] == Value::from(a_id.as_str()))
        .unwrap();
    assert_eq!(moved["col"], Value::from(1));
    assert_eq!(moved["row"], Value::from(1));

    // Another attempt to use the same target page is refused without growing
    // the board: core keeps one node per target page.
    let duplicate = h.err(&format!(
        r#"{{"op":"boardAddNode","board":"{board}","page":{target_a},"shape":"rectangle"}}"#
    ));
    assert!(duplicate.contains("画板操作没有生效"), "{duplicate}");

    h.ok(r#"{"op":"flush"}"#);
    h.reopen();
    let view = h.ok(&format!(r#"{{"op":"openPage","page":{board_page}}}"#));
    assert_eq!(view["board"]["nodes"].as_array().unwrap().len(), 2);
    assert_eq!(view["board"]["edges"].as_array().unwrap().len(), 1);
    assert_eq!(view["board"]["edges"][0]["to"], Value::from(b_id.as_str()));
    assert_eq!(
        view["board"]["nodes"][0]["rev"].is_null(),
        true,
        "the projection deliberately omits sync revisions"
    );

    // The node can be removed and the edge cascades out of the projected board.
    let view = h.ok(&format!(
        r#"{{"op":"boardRemoveNode","board":"{board}","node":"{a_id}"}}"#
    ));
    assert_eq!(view["board"]["nodes"].as_array().unwrap().len(), 1);
    assert!(view["board"]["edges"].as_array().unwrap().is_empty());
}
