#![windows_subsystem = "windows"]
mod batch;
mod gui;
#[cfg(test)]
mod interop;
mod vault;
fn main() {
    gui::run();
}
