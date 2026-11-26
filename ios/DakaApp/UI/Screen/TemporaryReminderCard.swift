import SwiftUI

/// 日程提醒（月历视图、单次/每周重复、完成本次）卡片与对话框（1:1 复刻 TemporaryReminderCard.kt + iOS 原生日期选择）
struct TemporaryReminderCardView: View {
    let reminders: [TemporaryReminder]
    let onAdd: (String, String, String, Date, Int, String, [Int]) -> Void
    let onUpdate: (TemporaryReminder) -> Void
    let onComplete: (String) -> Void
    let onDelete: (String) -> Void

    private enum SheetMode: Identifiable {
        case add
        case edit(TemporaryReminder)

        var id: String {
            switch self {
            case .add: return "add"
            case let .edit(rem): return "edit_\(rem.id)"
            }
        }

        var initialReminder: TemporaryReminder? {
            switch self {
            case .add: return nil
            case let .edit(rem): return rem
            }
        }
    }

    @State private var sheetMode: SheetMode?
    @State private var reminderToDelete: TemporaryReminder?
    @State private var selectedMonthDate: Date = Date()
    @State private var selectedDayString: String?

    var body: some View {
        let currentYearMonth = DateUtils.yearMonthFormatter.string(from: selectedMonthDate)
        let monthReminders = reminders.filter {
            DateUtils.yearMonthFormatter.string(from: $0.eventDate()) == currentYearMonth
        }
        let filteredReminders = monthReminders.filter { rem in
            guard let selectedDayString else { return true }
            return DateUtils.todayString(from: rem.eventDate()) == selectedDayString
        }.sorted { $0.dateTime < $1.dateTime }

        let groupedKeys = Array(Set(filteredReminders.map { DateUtils.todayString(from: $0.eventDate()) })).sorted()

        M3Card(cornerRadius: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("日程提醒")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(DakaColors.onSurface)
                        Text("支持月历视图、完成本次、每周重复")
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                    }
                    Spacer()
                    Button {
                        DakaHaptics.light()
                        sheetMode = .add
                    } label: {
                        Text("新增日程")
                            .font(.system(size: 12, weight: .semibold))
                    }
                    .buttonStyle(PrimaryButtonStyle())
                }

                MonthCalendarHeaderView(
                    selectedMonthDate: selectedMonthDate,
                    reminders: monthReminders,
                    selectedDayString: selectedDayString,
                    onPrevMonth: {
                        if let prev = DateUtils.calendar.date(byAdding: .month, value: -1, to: selectedMonthDate) {
                            selectedMonthDate = prev
                            selectedDayString = nil
                        }
                    },
                    onNextMonth: {
                        if let next = DateUtils.calendar.date(byAdding: .month, value: 1, to: selectedMonthDate) {
                            selectedMonthDate = next
                            selectedDayString = nil
                        }
                    },
                    onJumpToday: {
                        selectedMonthDate = Date()
                        selectedDayString = nil
                    },
                    onSelectDay: { dayStr in
                        DakaHaptics.light()
                        selectedDayString = (selectedDayString == dayStr) ? nil : dayStr
                    }
                )

                if groupedKeys.isEmpty {
                    Text(selectedDayString == nil ? "当前月份暂无日程提醒" : "所选日期暂无日程提醒")
                        .font(.system(size: 13))
                        .foregroundColor(DakaColors.onSurfaceVariant)
                }

                ForEach(groupedKeys, id: \.self) { dayKey in
                    Text(dayKey)
                        .font(.system(size: 13, weight: .bold))
                        .foregroundColor(DakaColors.primary)

                    let dayItems = filteredReminders.filter { DateUtils.todayString(from: $0.eventDate()) == dayKey }
                    ForEach(dayItems) { reminder in
                        M3Card(cornerRadius: 12, backgroundColor: DakaColors.surfaceVariant) {
                            VStack(alignment: .leading, spacing: 6) {
                                HStack(alignment: .top) {
                                    VStack(alignment: .leading, spacing: 4) {
                                        HStack(spacing: 6) {
                                            Text(reminder.title)
                                                .font(.system(size: 15, weight: .bold))
                                                .foregroundColor(DakaColors.onSurface)

                                            Text(reminderStateText(reminder))
                                                .font(.system(size: 10, weight: .medium))
                                                .foregroundColor(DakaColors.onSurfaceVariant)
                                                .padding(.horizontal, 8)
                                                .padding(.vertical, 2)
                                                .background(
                                                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                                                        .strokeBorder(DakaColors.outline.opacity(0.5), lineWidth: 1)
                                                )
                                        }

                                        let dtStr = DateUtils.monthDayTimeFormatter.string(from: reminder.eventDate())
                                        Text("\(dtStr) · \(reminder.getDisplayRepeatText()) · 提前\(reminder.advanceMinutes)分钟")
                                            .font(.system(size: 12))
                                            .foregroundColor(DakaColors.onSurfaceVariant)

                                        if !reminder.location.trimmingCharacters(in: .whitespaces).isEmpty {
                                            Text("地点：\(reminder.location)")
                                                .font(.system(size: 12))
                                                .foregroundColor(DakaColors.onSurfaceVariant)
                                        }
                                    }

                                    Spacer()

                                    HStack(spacing: 12) {
                                        Button {
                                            DakaHaptics.light()
                                            sheetMode = .edit(reminder)
                                        } label: {
                                            Image(systemName: "pencil")
                                                .foregroundColor(DakaColors.onSurfaceVariant)
                                        }
                                        .buttonStyle(.plain)

                                        Button {
                                            DakaHaptics.warning()
                                            reminderToDelete = reminder
                                        } label: {
                                            Image(systemName: "trash")
                                                .foregroundColor(DakaColors.error)
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }

                                if !reminder.content.trimmingCharacters(in: .whitespaces).isEmpty {
                                    Text(reminder.content)
                                        .font(.system(size: 13))
                                        .foregroundColor(DakaColors.onSurface)
                                }

                                Button {
                                    DakaHaptics.success()
                                    onComplete(reminder.id)
                                } label: {
                                    Text(reminder.isWeekly() ? "完成本次" : "标记完成")
                                        .font(.system(size: 12, weight: .medium))
                                }
                                .buttonStyle(OutlinedM3ButtonStyle())
                                .padding(.top, 2)
                            }
                            .padding(12)
                        }
                    }
                }
            }
            .padding(20)
        }
        .alert(
            "删除日程",
            isPresented: Binding(
                get: { reminderToDelete != nil },
                set: { if !$0 { reminderToDelete = nil } }
            ),
            presenting: reminderToDelete
        ) { target in
            Button("取消", role: .cancel) {
                reminderToDelete = nil
            }
            Button("删除", role: .destructive) {
                DakaHaptics.warning()
                onDelete(target.id)
                reminderToDelete = nil
            }
        } message: { target in
            Text("确定要删除日程「\(target.title)」吗？")
        }
        .sheet(item: $sheetMode) { mode in
            TemporaryReminderDialogSheet(
                initial: mode.initialReminder,
                onConfirm: { id, title, content, location, eventDate, advance, repeatType, weeklyDays in
                    if let id {
                        var copy = mode.initialReminder ?? TemporaryReminder(
                            id: id,
                            title: title,
                            dateTime: DateUtils.formatLocalDateTime(eventDate),
                            advanceMinutes: advance
                        )
                        copy.title = title
                        copy.content = content
                        copy.location = location
                        copy.dateTime = DateUtils.formatLocalDateTime(eventDate)
                        copy.advanceMinutes = advance
                        copy.repeatType = repeatType
                        copy.weeklyDays = weeklyDays
                        onUpdate(copy)
                    } else {
                        onAdd(title, content, location, eventDate, advance, repeatType, weeklyDays)
                    }
                    sheetMode = nil
                },
                onDismiss: {
                    sheetMode = nil
                }
            )
        }
    }

    private func reminderStateText(_ reminder: TemporaryReminder) -> String {
        switch reminder.state {
        case TemporaryReminder.STATE_ALERTING: return "待处理"
        case TemporaryReminder.STATE_SNOOZED: return "已稍后"
        case TemporaryReminder.STATE_MISSED: return "已错过"
        default: return "已安排"
        }
    }
}

private struct MonthCalendarHeaderView: View {
    let selectedMonthDate: Date
    let reminders: [TemporaryReminder]
    let selectedDayString: String?
    let onPrevMonth: () -> Void
    let onNextMonth: () -> Void
    let onJumpToday: () -> Void
    let onSelectDay: (String) -> Void

    var body: some View {
        let range = DateUtils.calendar.range(of: .day, in: .month, for: selectedMonthDate) ?? 1..<31
        let ymComps = DateUtils.calendar.dateComponents([.year, .month], from: selectedMonthDate)
        let todayStr = DateUtils.todayString()
        let todayYM = DateUtils.yearMonthFormatter.string(from: Date())
        let currentYM = DateUtils.yearMonthFormatter.string(from: selectedMonthDate)
        let countsByDay = Dictionary(grouping: reminders, by: { DateUtils.todayString(from: $0.eventDate()) })
            .mapValues(\.count)

        VStack(spacing: 8) {
            HStack {
                Button("上月", action: onPrevMonth)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(DakaColors.primary)
                Spacer()
                HStack(spacing: 8) {
                    Text(currentYM)
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(DakaColors.onSurface)
                    if currentYM != todayYM || selectedDayString != nil {
                        Button("今天", action: onJumpToday)
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(DakaColors.onPrimaryContainer)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(Capsule().fill(DakaColors.primaryContainer))
                    }
                }
                Spacer()
                Button("下月", action: onNextMonth)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(DakaColors.primary)
            }

            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(Array(range), id: \.self) { day in
                            let dayStr = String(format: "%04d-%02d-%02d", ymComps.year ?? 2026, ymComps.month ?? 1, day)
                            let count = countsByDay[dayStr] ?? 0
                            let isSelected = selectedDayString == dayStr
                            let isToday = dayStr == todayStr

                            Button {
                                onSelectDay(dayStr)
                            } label: {
                                VStack(spacing: 4) {
                                    Text(isToday ? "今" : "\(day)")
                                        .font(.system(size: 12, weight: isToday || isSelected ? .bold : .regular))
                                        .foregroundColor(isToday ? DakaColors.primary : DakaColors.onSurface)

                                    ZStack {
                                        Circle()
                                            .fill(count > 0 ? DakaColors.primary : DakaColors.outline.opacity(0.2))
                                            .frame(width: 16, height: 16)
                                        if count > 0 {
                                            Text("\(count)")
                                                .font(.system(size: 10, weight: .bold))
                                                .foregroundColor(DakaColors.onPrimary)
                                        }
                                    }
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 8)
                                .background(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .fill(isSelected ? DakaColors.primary.opacity(0.18) : DakaColors.surfaceVariant)
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                                .strokeBorder(
                                                    isToday ? DakaColors.primary : Color.clear,
                                                    lineWidth: isToday ? 1.5 : 0
                                                )
                                        )
                                )
                            }
                            .buttonStyle(.plain)
                            .id(dayStr)
                        }
                    }
                    .padding(.vertical, 1)
                }
                .onAppear {
                    scrollToHighlight(proxy: proxy, todayStr: todayStr, currentYM: currentYM, todayYM: todayYM)
                }
                .onChange(of: currentYM) { _ in
                    scrollToHighlight(proxy: proxy, todayStr: todayStr, currentYM: currentYM, todayYM: todayYM)
                }
            }
        }
    }

    private func scrollToHighlight(proxy: ScrollViewProxy, todayStr: String, currentYM: String, todayYM: String) {
        let targetId: String? = selectedDayString ?? (currentYM == todayYM ? todayStr : nil)
        guard let targetId else { return }
        DispatchQueue.main.async {
            withAnimation(.easeOut(duration: 0.25)) {
                proxy.scrollTo(targetId, anchor: .center)
            }
        }
    }
}

private struct TemporaryReminderDialogSheet: View {
    let initial: TemporaryReminder?
    let onConfirm: (String?, String, String, String, Date, Int, String, [Int]) -> Void
    let onDismiss: () -> Void

    @State private var title: String
    @State private var content: String
    @State private var location: String
    @State private var selectedDate: Date
    @State private var selectedTime: Date
    @State private var advanceText: String
    @State private var repeatType: String
    @State private var weeklyDays: Set<Int>
    @State private var error: String?

    private let dayOptions: [(Int, String)] = [
        (1, "周一"), (2, "周二"), (3, "周三"), (4, "周四"), (5, "周五"), (6, "周六"), (7, "周日")
    ]
    private let quickAdvanceOptions: [(Int, String)] = [
        (0, "准点"), (15, "15分"), (30, "30分"), (60, "60分")
    ]

    init(
        initial: TemporaryReminder?,
        onConfirm: @escaping (String?, String, String, String, Date, Int, String, [Int]) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.initial = initial
        self.onConfirm = onConfirm
        self.onDismiss = onDismiss

        let initDate = initial?.eventDate() ?? Date().addingTimeInterval(2 * 3600)
        _title = State(initialValue: initial?.title ?? "电话报告")
        _content = State(initialValue: initial?.content ?? "请按要求完成报告")
        _location = State(initialValue: initial?.location ?? "")
        _selectedDate = State(initialValue: initDate)
        _selectedTime = State(initialValue: initDate)
        _advanceText = State(initialValue: "\(initial?.advanceMinutes ?? 60)")
        _repeatType = State(initialValue: initial?.repeatType ?? TemporaryReminder.REPEAT_ONCE)
        _weeklyDays = State(initialValue: Set(initial?.weeklyDays ?? []))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    OutlinedLabeledField(label: "标题", text: $title)
                    OutlinedLabeledField(label: "备注", text: $content)
                    OutlinedLabeledField(label: "地点", text: $location)

                    HStack(spacing: 8) {
                        chipButton(
                            label: "单次",
                            selected: repeatType == TemporaryReminder.REPEAT_ONCE
                        ) {
                            repeatType = TemporaryReminder.REPEAT_ONCE
                            error = nil
                        }
                        chipButton(
                            label: "每周重复",
                            selected: repeatType == TemporaryReminder.REPEAT_WEEKLY
                        ) {
                            repeatType = TemporaryReminder.REPEAT_WEEKLY
                            error = nil
                        }
                    }

                    if repeatType == TemporaryReminder.REPEAT_ONCE {
                        M3Card(cornerRadius: 10, backgroundColor: DakaColors.surfaceVariant) {
                            DatePicker(
                                "日程日期",
                                selection: $selectedDate,
                                displayedComponents: .date
                            )
                            .datePickerStyle(.compact)
                            .environment(\.locale, Locale(identifier: "zh_CN"))
                            .tint(DakaColors.primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                        }
                    } else {
                        Text("重复星期")
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.onSurfaceVariant)
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(dayOptions, id: \.0) { option in
                                    let isSel = weeklyDays.contains(option.0)
                                    chipButton(label: option.1, selected: isSel) {
                                        DakaHaptics.light()
                                        if isSel { weeklyDays.remove(option.0) } else { weeklyDays.insert(option.0) }
                                        error = nil
                                    }
                                }
                            }
                        }
                    }

                    M3Card(cornerRadius: 10, backgroundColor: DakaColors.surfaceVariant) {
                        DatePicker(
                            "日程时间",
                            selection: $selectedTime,
                            displayedComponents: .hourAndMinute
                        )
                        .datePickerStyle(.compact)
                        .environment(\.locale, Locale(identifier: "zh_CN"))
                        .tint(DakaColors.primary)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        OutlinedLabeledField(
                            label: "提前提醒（分钟）",
                            text: Binding(
                                get: { advanceText },
                                set: {
                                    advanceText = String($0.filter(\.isNumber).prefix(4))
                                    error = nil
                                }
                            ),
                            placeholder: "60",
                            keyboardType: .numberPad
                        )

                        HStack(spacing: 6) {
                            ForEach(quickAdvanceOptions, id: \.0) { opt in
                                chipButton(
                                    label: opt.1,
                                    selected: Int(advanceText) == opt.0
                                ) {
                                    DakaHaptics.light()
                                    advanceText = "\(opt.0)"
                                    error = nil
                                }
                            }
                        }
                    }

                    if let error {
                        Text(error)
                            .font(.system(size: 12))
                            .foregroundColor(DakaColors.error)
                    }
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
            .keyboardDoneToolbar()
            .navigationTitle(initial == nil ? "新增日程" : "编辑日程")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消", action: onDismiss)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(initial == nil ? "保存" : "更新") {
                        validateAndSave()
                    }
                }
            }
        }
    }

    private func chipButton(label: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 13, weight: selected ? .semibold : .regular))
                .foregroundColor(selected ? DakaColors.onPrimaryContainer : DakaColors.onSurfaceVariant)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(selected ? DakaColors.primaryContainer : DakaColors.surfaceVariant)
                )
        }
        .buttonStyle(.plain)
    }

    private func validateAndSave() {
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedTitle.isEmpty else {
            DakaHaptics.error()
            error = "标题不能为空"
            return
        }

        guard let advance = Int(advanceText.trimmingCharacters(in: .whitespaces)),
              (0...1440).contains(advance) else {
            DakaHaptics.error()
            error = "提前分钟需在0-1440之间"
            return
        }

        let now = Date()
        let timeHM = DateUtils.hourMinute(from: selectedTime)
        let baseDate: Date
        if repeatType == TemporaryReminder.REPEAT_ONCE {
            baseDate = selectedDate
        } else {
            if weeklyDays.isEmpty {
                DakaHaptics.error()
                error = "请选择每周重复的星期"
                return
            }
            baseDate = now
        }

        let eventDate = DateUtils.combine(date: baseDate, hour: timeHM.hour, minute: timeHM.minute, second: 0)
        if repeatType == TemporaryReminder.REPEAT_ONCE {
            if eventDate < now {
                DakaHaptics.error()
                error = "事件时间不能早于当前时间"
                return
            }
            if eventDate.addingTimeInterval(TimeInterval(-advance * 60)) < now {
                DakaHaptics.error()
                error = "提醒触发时间已过，请调整"
                return
            }
        }

        DakaHaptics.success()
        onConfirm(
            initial?.id,
            trimmedTitle,
            content.trimmingCharacters(in: .whitespacesAndNewlines),
            location.trimmingCharacters(in: .whitespacesAndNewlines),
            eventDate,
            advance,
            repeatType,
            weeklyDays.sorted()
        )
    }
}
