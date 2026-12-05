use crate::player::Player;
use crate::shell::{Signal, Signals};

fn tooltip(player: &Player) -> String {
    match player.current() {
        Some(track) => format!("{} — {}", track.artist, track.title),
        None => "ponos".to_string(),
    }
}

#[cfg(target_os = "linux")]
mod platform {
    use std::time::Duration;

    use ksni::blocking::TrayMethods;
    use ksni::menu::{MenuItem, StandardItem};

    use super::*;

    struct PonosTray {
        player: Player,
        signals: Signals,
        icons: Vec<ksni::Icon>,
    }

    impl ksni::Tray for PonosTray {
        fn id(&self) -> String {
            "ponos-music".into()
        }

        fn title(&self) -> String {
            "ponos".into()
        }

        fn icon_name(&self) -> String {
            String::new()
        }

        fn icon_pixmap(&self) -> Vec<ksni::Icon> {
            self.icons.clone()
        }

        fn tool_tip(&self) -> ksni::ToolTip {
            ksni::ToolTip { title: tooltip(&self.player), ..Default::default() }
        }

        fn activate(&mut self, _x: i32, _y: i32) {
            log::info!("tray: activate");
            self.signals.send(Signal::Show);
        }

        fn secondary_activate(&mut self, _x: i32, _y: i32) {
            self.player.toggle();
        }

        fn menu(&self) -> Vec<MenuItem<Self>> {
            let playing = self.player.is_playing();
            vec![
                StandardItem {
                    label: crate::i18n::t("Открыть ponos").into(), activate: Box::new(|tray: &mut Self| tray.signals.send(Signal::Show)), ..Default::default()
                }
                .into(),
                MenuItem::Separator,
                StandardItem {
                    label: if playing { crate::i18n::t("Пауза").into() } else { crate::i18n::t("Играть").into() },
                    activate: Box::new(|tray: &mut Self| tray.player.toggle()),
                    ..Default::default()
                }
                .into(),
                StandardItem { label: crate::i18n::t("Следующий трек").into(), activate: Box::new(|tray: &mut Self| tray.player.next()), ..Default::default() }.into(),
                StandardItem {
                    label: crate::i18n::t("Предыдущий трек").into(), activate: Box::new(|tray: &mut Self| tray.player.previous()), ..Default::default()
                }
                .into(),
                MenuItem::Separator,
                StandardItem { label: crate::i18n::t("Выход").into(), activate: Box::new(|tray: &mut Self| tray.signals.send(Signal::Quit)), ..Default::default() }.into(),
            ]
        }
    }

    fn icons() -> Vec<ksni::Icon> {
        [32u32, 64]
            .into_iter()
            .map(|size| {
                let (rgba, width, height) = crate::shell::icon_rgba(size);
                let data = rgba.as_chunks::<4>().0.iter().flat_map(|pixel| [pixel[3], pixel[0], pixel[1], pixel[2]]).collect();
                ksni::Icon { width: width as i32, height: height as i32, data }
            })
            .collect()
    }

    pub fn spawn(player: Player, signals: Signals, wait: bool) -> bool {
        let started = std::time::Instant::now();
        let handle = loop {
            let tray = PonosTray { player: player.clone(), signals: signals.clone(), icons: icons() };
            match tray.spawn() {
                Ok(handle) => break handle,
                Err(error) => {
                    if !wait || started.elapsed() > Duration::from_secs(20) {
                        log::warn!("tray unavailable: {error}");
                        return false;
                    }
                    std::thread::sleep(Duration::from_millis(500));
                }
            }
        };
        std::thread::Builder::new()
            .name("tray-refresh".into())
            .spawn(move || {
                let mut last = (u64::MAX, false);
                loop {
                    std::thread::sleep(Duration::from_millis(700));
                    let current = (player.with(|state| state.revision), player.is_playing());
                    if current != last {
                        last = current;
                        if handle.update(|_| {}).is_none() {
                            return;
                        }
                    }
                }
            })
            .expect("tray refresh thread");
        true
    }
}

#[cfg(windows)]
mod platform {
    use std::time::Duration;

    use tray_icon::menu::{Menu, MenuEvent, MenuItem, PredefinedMenuItem};
    use tray_icon::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
    use windows_sys::Win32::UI::WindowsAndMessaging::{DispatchMessageW, MSG, PM_REMOVE, PeekMessageW, TranslateMessage};

    use super::*;

    pub fn spawn(player: Player, signals: Signals, _wait: bool) -> bool {
        let (ready_tx, ready_rx) = std::sync::mpsc::channel();
        std::thread::Builder::new()
            .name("tray".into())
            .spawn(move || {
                let menu = Menu::new();
                let open = MenuItem::new(crate::i18n::t("Открыть ponos"), true, None);
                let toggle = MenuItem::new(crate::i18n::t("Играть / пауза"), true, None);
                let next = MenuItem::new(crate::i18n::t("Следующий трек"), true, None);
                let previous = MenuItem::new(crate::i18n::t("Предыдущий трек"), true, None);
                let quit = MenuItem::new(crate::i18n::t("Выход"), true, None);
                let separator = PredefinedMenuItem::separator();
                let separator_end = PredefinedMenuItem::separator();
                let _ = menu.append_items(&[&open, &separator, &toggle, &next, &previous, &separator_end, &quit]);
                let (rgba, width, height) = crate::shell::icon_rgba(32);
                let icon = tray_icon::Icon::from_rgba(rgba, width, height).ok();
                let mut builder = TrayIconBuilder::new().with_menu(Box::new(menu)).with_tooltip("ponos").with_menu_on_left_click(false);
                if let Some(icon) = icon {
                    builder = builder.with_icon(icon);
                }
                let tray = match builder.build() {
                    Ok(tray) => tray,
                    Err(error) => {
                        log::warn!("tray unavailable: {error}");
                        let _ = ready_tx.send(false);
                        return;
                    }
                };
                let _ = ready_tx.send(true);
                let mut last_revision = u64::MAX;
                loop {
                    unsafe {
                        let mut message: MSG = std::mem::zeroed();
                        while PeekMessageW(&mut message, std::ptr::null_mut(), 0, 0, PM_REMOVE) != 0 {
                            TranslateMessage(&message);
                            DispatchMessageW(&message);
                        }
                    }
                    while let Ok(event) = MenuEvent::receiver().try_recv() {
                        if event.id == open.id() {
                            signals.send(Signal::Show);
                        } else if event.id == toggle.id() {
                            player.toggle();
                        } else if event.id == next.id() {
                            player.next();
                        } else if event.id == previous.id() {
                            player.previous();
                        } else if event.id == quit.id() {
                            signals.send(Signal::Quit);
                        }
                    }
                    while let Ok(event) = TrayIconEvent::receiver().try_recv() {
                        if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                            signals.send(Signal::Show);
                        }
                    }
                    let revision = player.with(|state| state.revision);
                    if revision != last_revision {
                        last_revision = revision;
                        let _ = tray.set_tooltip(Some(tooltip(&player)));
                    }
                    std::thread::sleep(Duration::from_millis(30));
                }
            })
            .expect("tray thread");
        ready_rx.recv_timeout(Duration::from_secs(5)).unwrap_or(false)
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
mod platform {
    use super::*;

    pub fn spawn(_player: Player, _signals: Signals, _wait: bool) -> bool {
        false
    }
}

pub fn spawn(player: Player, signals: Signals, wait: bool) -> bool {
    platform::spawn(player, signals, wait)
}
