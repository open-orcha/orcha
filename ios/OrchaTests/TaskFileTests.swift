import Foundation
import Testing
@testable import Orcha

/// Files of a task and of its comments: CSV as a table, JSON with line breaks, the browser, a picture
/// that cannot load. And the schedule and the words of "Make recurring".

@Suite struct FileTableTests {
    @Test func quotesAndLineBreaksStayInTheirCell() {
        let t = FileTable("Plant,Note\r\nBasil,\"Sun, no wind\"\r\nMint,\"a \"\"big\"\" pot\nin shade\"\r\n", name: "a.csv")
        #expect(t.rows == [["Plant", "Note"], ["Basil", "Sun, no wind"], ["Mint", "a \"big\" pot\nin shade"]])
        #expect(t.columns == 2 && t.note == nil && t.longest == [5, 12])
    }

    @Test func aShortRowIsFilledAndTheLastLineCounts() {
        #expect(FileTable("a,b,c\n1\n2,3", name: "a.csv").rows == [["a", "b", "c"], ["1", "", ""], ["2", "3", ""]])
        #expect(FileTable("a\tb\n1,5\t2", name: "A.TSV").rows == [["a", "b"], ["1,5", "2"]])
        // A quote in the middle of a cell is only a letter.
        #expect(FileTable("5\" pot,x", name: "a.csv").rows == [["5\" pot", "x"]])
    }

    @Test func anEmptyFileHasNoRows() {
        for text in ["", "\n", "\r\n\r\n", ",,\n"] { #expect(FileTable(text, name: "a.csv").rows.isEmpty) }
    }

    @Test func aLongOrWideFileSaysWhatItShows() {
        func file(_ rows: Int, _ columns: Int) -> FileTable {
            FileTable((0..<rows).map { r in (0..<columns).map { "\(r).\($0)" }.joined(separator: ",") }.joined(separator: "\n"), name: "a.csv")
        }
        // The header does not count as a row.
        #expect(file(201, 40).rows.count == 201 && file(201, 40).note == nil)
        let long = file(202, 3)
        #expect(long.rows.count == 201 && long.note == "Showing the first 200 rows.")
        let wide = file(3, 41)
        #expect(wide.columns == 40 && wide.rows.allSatisfy { $0.count == 40 } && wide.note == "Showing the first 40 columns.")
        #expect(file(500, 50).note == "Showing the first 200 rows and 40 columns.")
    }

    @Test func jsonGetsLineBreaksAndKeepsItsOrderAndNumbers() {
        #expect(FileJson.pretty(#"{"b":0.1,"a":[1,{"x":"a,b:{\\\"}"}],"e":{},"f":[ ]}"#) == #"""
        {
          "b": 0.1,
          "a": [
            1,
            {
              "x": "a,b:{\\\"}"
            }
          ],
          "e": {},
          "f": []
        }
        """#)
        #expect(FileJson.pretty("{\"a\": 1") == "{\"a\": 1" && FileJson.pretty("12") == "12" && FileJson.pretty("") == "")
    }

    @Test func aPreparedFileIsATableOrText() {
        #expect(FileTextPreview.prepare("a,b", name: "x.csv", csv: true, json: false, truncated: false).table?.columns == 2)
        let json = FileTextPreview.prepare("[1]", name: "x.json", csv: false, json: true, truncated: false)
        #expect(json.text == "[\n  1\n]" && json.table == nil)
        // The start of a long file stays as it is, also when it happens to be JSON.
        #expect(FileTextPreview.prepare("[1]", name: "x.json", csv: false, json: true, truncated: true).text == "[1]")
        #expect(FileTextPreview.prepare("[1]", name: "x.txt", csv: false, json: false, truncated: false).text == "[1]")
    }
}

@Suite struct TaskFileRuleTests {
    private func version(_ json: String) throws -> DeliverableVersionDto {
        try JSONDecoder().decode(DeliverableVersionDto.self, from: Data(json.utf8))
    }

    @Test func theBrowserOpensAPathOfThePairedServerOnly() throws {
        let path = "/api/tasks/t/deliverables/d/versions/2/raw"
        #expect(DeliverableUx.browserURL("http://192.168.1.2:8001", try version(#"{"version":2,"raw_url":"\#(path)"}"#))?.absoluteString == "http://192.168.1.2:8001" + path)
        for bad in ["https://evil.example/x", "//evil.example/api/x", "/login"] {
            #expect(DeliverableUx.browserURL("http://h", try version(#"{"version":2,"raw_url":"\#(bad)"}"#)) == nil)
        }
        #expect(DeliverableUx.browserURL("http://h", try version(#"{"version":2}"#)) == nil)
        #expect(DeliverableUx.browserURL(nil, try version(#"{"version":2,"raw_url":"\#(path)"}"#)) == nil)
    }

    @Test func aKindWithoutAPreviewGoesToTheBrowser() {
        for kind in ["markdown", "text", "csv", "json", "image", "pdf"] { #expect(DeliverableUx.hasPreview(kind)) }
        #expect(!DeliverableUx.hasPreview("file"))
    }

    @Test func aFailedPictureKeepsItsNameAndSize() {
        let a = CommentAttachments.Attachment(id: "u_shelf.png", name: "shelf.png", size: 2048, contentType: "image/png", kind: .image, url: "/api/x")
        #expect(CommentAttachments.failedImageLabel(a) == "Image attachment shelf.png, 2.0\u{00A0}KB. Couldn't load this image.")
    }

    @Test func aRoutineTakesTheChangedWords() {
        let task = TaskDto(id: "t1", title: "Oil the shelf")
        func draft(_ title: String, _ dod: String) -> TaskRoutineDraft {
            TaskRoutineUx.draft(from: task, title: title, definitionOfDone: dod, agents: [], cron: "0 9 1 * *", timezone: "UTC", skipIfOpen: true)
        }
        #expect(draft(" Oil it \n", " dry ").title == "Oil it" && draft("a", " dry ").definitionOfDone == "dry")
        #expect(draft("Oil it", "dry").isComplete && !draft("  ", "dry").isComplete && !draft("Oil it", "\n").isComplete)
        #expect(draft("a", "b").originTaskId == "t1" && draft("a", "b").cron == "0 9 1 * *")
    }

    @Test func aCheckOfAnOlderScheduleShowsNothing() throws {
        let answer = try JSONDecoder().decode(TaskRoutinePreviewDto.self, from: Data(#"{"valid":true,"schedule_text":"Every hour at :20"}"#.utf8))
        #expect(TaskRoutineUx.preview(("20 * * * *", answer), for: "20 * * * *") == answer)
        #expect(TaskRoutineUx.preview(("20 * * * *", answer), for: "5 16 12 * *") == nil)
        #expect(TaskRoutineUx.preview(nil, for: "20 * * * *") == nil)
    }

    @Test func theTimeOfThePickerGoesIntoTheSchedule() throws {
        let time = try #require(Calendar.current.date(bySettingHour: 16, minute: 5, second: 0, of: .now))
        var form = RoutineScheduleForm(preset: .monthly, minute: 20, monthDay: 12)
        #expect(RoutineScheduleUx.toCron(form.at(time)) == "5 16 12 * *")
        form.preset = .hourly
        #expect(RoutineScheduleUx.toCron(form.at(time)) == "20 * * * *")
    }
}
