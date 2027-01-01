# Scenarios: thử logic nghiệp vụ bằng flow có sẵn

> Bản trên wiki: [VI-Scenarios](https://github.com/nquangit/Corestra/wiki/VI-Scenarios) · [English](https://github.com/nquangit/Corestra/wiki/Scenarios)

Tab **Scenarios** (ngay sau Manual Testing) chạy các flow của bạn theo nhiều cách khác thường rồi kiểm tra một điều phải luôn đúng: bỏ một bước, gửi hai lần, gửi cùng lúc, dùng lại giá trị cũ, gửi dưới tên người khác, số tiền lạ. Ví dụ điều phải đúng: "số dư không được tăng", "người kia phải bị từ chối".

Mỗi case gửi **request thật**, và nhiều case lặp lại thanh toán, đơn hàng hay chuyển tiền. Chỉ dùng tài khoản test, đặt giới hạn, và chỉ thử hệ thống bạn được phép test.

"Scenario" trong **Access Testing** (biến `{{scenario.*}}` và Scenario Policy của setup) là thứ khác, không liên quan tới tab này: xem [Access Testing nâng cao](ACCESS_ADVANCED.md).

## 1. Hai phần: Library và Tests

- **Library**: kho kịch bản dùng chung cho mọi project. Một kịch bản nói thử những gì và điều gì phải luôn đúng, không chứa host, flow, tài khoản hay token.
- **Tests**: các bài test của project đang mở. Mỗi bài test là **một kịch bản chạy trên một flow**, kèm những gì kịch bản hỏi (flow nào đọc số dư, chạy dưới tên ai, giới hạn…) và kết quả riêng của nó.

Bài test không bao giờ sửa kịch bản và không tạo kịch bản mới. Một kịch bản dùng được cho nhiều flow: mỗi flow là một bài test.

## 2. Tạo bài test

Chuột phải tab flow trong Flowise hoặc Manual Testing → **Test this flow…**, hoặc bấm **+ New test** ở trang Tests. Corestra xét từng kịch bản trong kho với flow đó và chia thành các nhóm:

| Nhóm | Nghĩa |
| --- | --- |
| **Ready to test** | Chạy được ngay; ghi số case và số request ước tính |
| **Needs something from you** | Dùng được, còn thiếu điều được nêu bên cạnh, ví dụ nơi đọc số dư |
| **Probably shows nothing here, but can be tried** | Đọc các request thì có vẻ không thử được gì, kèm lý do. Suy đoán này có thể sai (ví dụ một GET vẫn thay đổi dữ liệu), nên bạn vẫn tick được |
| **Does not fit this flow** | Không có gì để thử, kèm lý do |

Tick các kịch bản rồi bấm **Prepare tests**. **Chưa gửi gì cho tới khi bạn bấm ▶ Test**; thông báo ở dưới có **Undo**. Trong Library, nút **Use in a test…** làm việc tương tự với kịch bản đang mở.

Phần điền nằm trên kế hoạch của bài test:

| Dòng | Ý nghĩa |
| --- | --- |
| Tên function, ví dụ `transfer` | Flow đứng sau tên đó và chỗ của từng giá trị. Nếu bài test khác đã chọn cho cùng tên, nút **Use …** đưa lại lựa chọn đó. Nếu flow đã chọn mà thiếu một giá trị, nút **Choose where … is…** mở đúng chỗ cần chỉ. Nếu bước khác cũng gửi một giá trị cùng tên, dòng này nêu tên bước đó. Đổi chỗ giá trị của function mà bài test khác đang dùng thì Corestra hỏi: chỉ bài này hay tất cả |
| **Not used** | Function không bắt buộc. Bỏ qua thì các điều phải đúng cần tới nó không được kiểm tra, và kết quả ghi rõ điều đó |
| **Run as** | Session của mỗi người mà kịch bản dùng: bạn, người kia, và những [người có tên](#những-người-có-tên) như `maker`, `checker`. Mỗi người phải là một session khác nhau. **As captured** (chỉ cho bạn) = gửi như lúc capture, không áp session |
| **Values** | Giá trị kịch bản hỏi, ví dụ tỉ giá. Chỉ đổi cho bài test này. Dán nhiều dòng thì mỗi dòng là một giá trị (`500, 1000, 5000`), và ghi chú cạnh ô nói có mấy giá trị. *sent as one text* nghĩa là kịch bản không có **For each value** cho ô này, nên cả danh sách được gửi như một chuỗi |
| **Reset** | Function chạy trước mỗi case để đưa mọi thứ về chỗ cũ, ví dụ làm trống giỏ hàng. Chỉ nhận function không có tham số; chạy dưới tên người thứ nhất |
| **Limits** | Dừng sau bao nhiêu request (mặc định 500, tối đa 20.000), hoặc khi bước quyết định đã gửi đủ số lần bạn cho phép; chờ bao nhiêu ms trước khi đọc lại giá trị |

**Reset** và **Limits** nằm sau **▸ More**; dòng đó luôn ghi giá trị đang dùng. Khi xem **Results**, cả phần điền gập thành một dòng **▸ Settings**, bấm để mở.

**Bước quyết định** là request mà câu trả lời cho biết việc đó được nhận hay bị từ chối, và là request được gửi cùng lúc. Corestra lấy request cuối cùng làm thay đổi dữ liệu (method khác GET/HEAD/OPTIONS). Nếu sau bước thanh toán còn bước xác nhận hay ghi log bằng POST, hãy chọn đúng bước thanh toán ở **Step that decides** trong hộp thoại function. Khi có nhiều bước thay đổi dữ liệu mà bạn chưa chọn, một dòng ghi chú trên kế hoạch nêu bước Corestra đang lấy. Khi chưa chọn mà một bước trước bị từ chối còn bước sau được nhận, kết quả chỉ là **Check** và nêu tên cả hai bước.

Dòng trạng thái cho biết sẽ có bao nhiêu case, khoảng bao nhiêu request, hoặc **Not ready** kèm lý do.

Danh sách bài test xếp theo flow. Dòng thứ hai nói bài test còn thiếu gì, hoặc chạy dưới tên ai và kết quả lần cuối.

**Khi cài đặt thay đổi.** Đổi người chạy, giá trị, flow hoặc vị trí của giá trị thì kết quả cũ vẫn còn, kèm ghi chú *settings changed since*: chạy lại để đánh giá theo cài đặt mới. Sửa step bên trong flow thì không được báo.

**Khi kịch bản thay đổi.** Bài test luôn dùng bản kịch bản mới nhất trong kho, và giữ bản đã dùng ở lần chạy cuối: kết quả cũ hiện ghi chú *The scenario changed since this run*. Nếu kịch bản không còn trong kho, bài test vẫn chạy bằng bản nó giữ; **Add to Library** đưa bản đó trở lại. Trước khi bạn xoá file một kịch bản, các bài test của nó nhận bản mới nhất.

**Function.** View **Functions** trên thanh icon bên phải (mở được từ mọi tab) liệt kê các flow đã được đặt tên và chỗ giá trị của chúng. **▶ Try once** chạy thử một lần, cũng gửi request thật. Tạo nhanh: chuột phải một flow trong Flowise hoặc Manual Testing → **Make a function of this flow…**. Request trong Repeater gọi cùng các function này theo tên (xem [Gọi function](CALL_FUNCTIONS.md)), nên mỗi tên chỉ dùng một lần, và tạo bài test mới không bao giờ thêm tham số vào function đã có: Corestra tạo function mới. Khi xoá, đổi tên, bỏ tham số hoặc thêm một tham số bắt buộc, Corestra báo các request Repeater đang gọi nó sẽ bị chặn, nhưng không liệt kê được chúng. Xoá function không xoá flow; bài test dùng nó báo *its function was deleted* và chờ bạn chọn cái khác. Trước khi xoá một flow, Corestra nêu các function và bài test đang dùng flow đó.

**Chọn tham số và kết quả bằng dấu tick.** Hộp thoại function liệt kê những chỗ đáng chú ý nhất của flow, kèm giá trị hiện có; tên sửa được ngay trong dòng.

- Với function mới, Corestra tick sẵn nhiều nhất ba chỗ mỗi bên theo tên của chúng: số tiền, số lượng, giá, mã, người nhận, vai trò, id cho **Parameters**; số dư, id mới, token, trạng thái cho **Results**. Bỏ tick nếu không cần. Các chỗ còn lại nằm sau **+ N more places…**.
- *Path · part 3* là một phần của đường dẫn, ví dụ `88214` trong `/api/orders/88214/pay`. Giá trị được ghi vào ở dạng percent-encoding. Nếu đường dẫn trong flow đổi khác, function báo chỗ đó không còn.
- *every id in orders* đọc mọi `id` của một danh sách và trả về một mảng JSON như `[88214,88213]`. Danh sách rỗng thì được báo là không đọc được.
- Tham số mà lời gọi không ghi ra thì được gửi như lúc capture.
- **Try once** ở cuối hộp thoại chạy function chưa lưu với các giá trị đó, dưới tên người bạn chọn, và hiện kết quả cùng từng câu trả lời. Nó gửi request thật.

**Function chỉ là một phần của flow.** Trong hộp thoại function, **Steps from … to …** chọn bước đầu và bước cuối; mặc định là cả flow. Nhờ vậy có thể áp mã giảm giá ba lần, hoặc nhảy thẳng tới bước cuối, mà không phải chép flow. Chỉ các bước đó được gửi, được thay đổi và được tính vào số request; số thứ tự của bước vẫn là số trong flow. Quy tắc và giá trị mặc định ở Flow settings vẫn áp dụng.

- **From the steps left out** liệt kê giá trị mà một bước bị bỏ ra đáng lẽ tạo ra, ví dụ *cartId, set by 1 Create cart*. Dấu tick biến nó thành tham số của function; khi bạn đổi khoảng bước, dấu tick có sẵn. Giá trị đã có mặc định trong Flow settings thì được gửi bằng mặc định đó. Không có gì điền vào thì bài test ghi **Not ready** và không gửi gì.
- **Sent as captured** là giá trị nằm sẵn trong request (token, id) mà Corestra nhận ra là do bước bị bỏ ra trả về. Nó được gửi nguyên như lúc capture nên có thể đã hết hạn: server từ chối vì vậy không có nghĩa là server kiểm tra đúng. Danh sách này dựa trên các response đã lưu, nên có thể thiếu.
- Lựa chọn không còn nằm trong khoảng bước (tham số, kết quả, bước quyết định) được nêu tên và chờ bạn chọn lại.
- Nếu bước đầu hoặc bước cuối bị xoá khỏi flow, hay bị kéo sang sai thứ tự, function dừng và nói cần chọn lại; Corestra không tự chạy cả flow thay vào đó.
- **Retry flow from start** quay về bước đầu của phần đã chọn. **Run flow** vẫn chạy trọn flow kia.

**Function gồm nhiều bước.** Khi chuẩn bị cho một case cần vài flow, một điều kiện, hoặc nhiều người, ghép các function thành một function mới trong view **Functions**: xem [Function gồm nhiều bước](STEP_FUNCTIONS.md).

## 3. Mẫu có sẵn trong Library

Mẫu không sửa được: dùng luôn, hoặc bấm **Duplicate to edit**. **+ New scenario** tạo kịch bản trống.

| Mẫu | Tìm gì |
| --- | --- |
| **Break the flow** | Bước mà server tin quá mức: mỗi case đổi một request |
| **Swap people** | Gửi từng request có chứa id, hoặc giá trị của bước trước, dưới tên người kia. Cần có user thứ hai trong Authentication |
| **Approve your own request** | Người tạo yêu cầu tự duyệt được yêu cầu của mình |
| **One account with both roles** | Một tài khoản có cả hai quyền tạo và duyệt mà duyệt được yêu cầu của chính nó |
| **Skip the approval** | Yêu cầu chưa duyệt mà vẫn được thực hiện (chi tiền, phát hành…) |
| **Edit after the approval** | Yêu cầu đã duyệt rồi mà người tạo vẫn sửa được số tiền. App nhận thay đổi rồi bắt duyệt lại cũng an toàn, nhưng ở đây hiện là "Rule broken": xem trạng thái sau khi sửa để phân biệt |
| **Used value again** | Mã, token hoặc id chỉ được dùng một lần mà dùng lại được, hoặc giá trị của lần chạy này đi cùng giá trị của lần khác |
| **Same request at once** | Giới hạn được kiểm tra quá muộn: gửi request thay đổi dữ liệu cuối cùng nhiều lần cùng lúc (mặc định 10, tối đa 30) |
| **Broken values** | Gửi id hỏng, số lạ và sai kiểu JSON vào một field; server phải từ chối tất cả. Trước mỗi giá trị hỏng, một giá trị đúng (**good**, bạn điền) được gửi và phải được nhận. Field được phép rỗng hoặc `null` thì bỏ giá trị đó khỏi danh sách |
| **Odd amounts** | Số tiền âm, rất nhỏ, rất lớn, `null`, dạng mũ, rỗng. Case đầu gửi thật một số tiền bình thường (**usual**) |
| **Currency rounding** | Làm tròn khi đổi tiền: lặp lại nhiều lần có sinh ra tiền không. Mọi lần chuyển phải được nhận, nếu không thì case không có kết luận |
| **Find a loop that pays** | Thứ tự thao tác làm số dư tăng lên |
| **Guess a code** | Gửi một mã sai (OTP, coupon, mật khẩu) nhiều lần: sau vài lần bị từ chối, server có chặn không. Điền mã đúng vào **right**: nó được gửi một lần trước các mã sai; không có mã đúng thì kết quả tốt nhất là **Check**. Tài khoản đang thử có thể bị khoá một lúc |

### Người tạo và người duyệt

Bốn mẫu **Approve your own request**, **One account with both roles**, **Skip the approval** và **Edit after the approval** hỏi bốn câu khác nhau, nên là bốn bài test riêng: thiếu tài khoản cho mẫu này thì vẫn chạy được mẫu kia.

- Cần các function `create` (trả về `id`), `approve(id)`, và `release(id)` cho mẫu thứ ba; mẫu thứ tư cần `edit(id, amount)`, và nên có `details(id)` để đọc lại số tiền. `status(id)` không bắt buộc, nhưng nên có: nó đọc trạng thái thật của yêu cầu, và phần **Values** hỏi trạng thái đó được viết thế nào khi đã duyệt (`APPROVED`).
- Mỗi mẫu làm cách bình thường trước, trên một yêu cầu riêng, để chứng tỏ việc duyệt chạy được. Sau đó mới thử điều bị cấm trên một yêu cầu mới.
- Tài khoản tạo mà không có quyền duyệt thì server từ chối vì thiếu quyền; điều đó chưa nói gì về việc tự duyệt. Muốn thử đúng chỗ đó, dùng **One account with both roles** với một tài khoản có cả hai quyền.

**Xem nhanh trước khi viết bài test:** chuột phải một bước trong Manual Testing hoặc Flowise → **Send as** → chọn người: mỗi bước gửi dưới tên một người, ví dụ tạo bằng `maker01` rồi duyệt bằng `checker01`. Session profile của người đó phải đang bật. Menu này ghi header `X-Corestra-User` vào request của bước; header không tới server. Cách này chỉ cho bạn xem câu trả lời, không có kết luận nào.

## 4. Chạy

- **Plan**: các bước và các điều phải đúng, lấy từ kịch bản và chỉ để xem.
- **Steps**: bảng bước × kiểu thay đổi. Bấm một ô để bật/tắt, chỉ cho bài test này. Sau khi chạy, bấm ô để mở kết quả; bật/tắt bằng chuột phải. Bằng bàn phím: các phím mũi tên để chọn ô, **Space** để bật/tắt, **Enter** để mở kết quả.
- **Results**: danh sách case.

Khi bài test đã đủ thông tin và có kết quả, phần cài đặt gập thành một dòng, ví dụ `▸ Alice, other person Bob · 2 functions · stops after 500 requests · Change`. Bấm vào dòng đó để mở lại; thiếu mục nào thì nó tự mở.

**▶ Test** bắt đầu, cũng nút đó thành **■ Stop**. Mỗi lúc chỉ một lần chạy. **Test several…** trong menu của danh sách chạy nhiều bài test lần lượt; **Stop** dừng tất cả.

Khi chạy, Corestra:

- Chạy flow nguyên bản trước khi thử các thay đổi của nó. Nếu bản nguyên không chạy được thì không so sánh gì.
- Đọc các giá trị cần theo dõi một lần trước. Giá trị tự thay đổi thì không được dùng làm bằng chứng.
- Áp dụng **Request throttle** của project. Nếu throttle thấp hơn số request gửi cùng lúc thì chúng không đi thành một loạt, và có cảnh báo.
- Dừng sớm và nói lý do khi mười case liên tiếp không đi tới đâu.

**Mất session giữa chừng.** Corestra đăng nhập lại một lần rồi gửi lại từ request bị mất session (không áp dụng cho **As captured**). Nếu sau request đó đã có một bước làm thay đổi dữ liệu, Corestra **không** gửi lại, trừ khi bước ấy bị từ chối hoặc chưa được gửi: gửi lại có thể thực hiện thao tác hai lần. Khi đó case là **No verdict**, Corestra chỉ đăng nhập lại cho case sau.

Session mới không chắc giống session cũ: nó chưa đi qua các bước trước, hoặc nó thay cho chính session mà bạn đang kiểm tra xem đã chết chưa. Vì vậy, khi phải đăng nhập lại *sau khi* đã có request của case được nhận, câu trả lời của các request sau đó không dùng để kết luận: case là **No verdict**. Giá trị thay đổi (ví dụ số dư) vẫn là bằng chứng. Muốn thử "đăng xuất rồi session cũ phải chết" thì đặt lệnh gọi sau đăng xuất là **Must be refused** và bật **An ended session counts as refused**: 401 khi đó là từ chối, Corestra không đăng nhập lại.

**Thứ chỉ dùng được một lần.** Nếu mã giảm giá đã hết sau lần chạy bình thường, mọi case sau đều bị từ chối, và đó không phải là bảo vệ. Khi các case cuối chỉ OK vì bị từ chối, Corestra chạy lại một lần flow nguyên bản (hoặc case gần nhất đã chạy được), hiện ở dòng **At the end: …**. Nếu lần này cũng bị từ chối, các case đó đổi thành **No verdict**: mã đã hết (chọn function **Reset**), hoặc giữa chừng server bắt đầu từ chối mọi thứ, ví dụ firewall chặn khi thử một danh sách dài. Nếu case được chạy lại vốn là một phát hiện thì chúng thành **Check**. Nếu nó lại được nhận, dòng này là OK (*Accepted again…*) chứ không thêm một phát hiện thứ hai; request đó vẫn được gửi thật thêm một lần. Nếu một case sau đó đã được nhận thì không cần chạy thêm. Khi hết giới hạn request hoặc bạn bấm Stop, kết quả ghi rõ là chưa kiểm tra điều này.

**Server làm chậm.** Nếu một case được chấp nhận mà không làm giá trị nào thay đổi, thay đổi của nó có thể tới trễ và rơi vào case sau. Trong lúc còn nghi ngờ đó, case sau chỉ là **Check** và nêu tên case trước: chạy lại riêng nó để chắc. Corestra chỉ đợi như vậy ở lần đầu gặp; sau đó, trước một **Normal run** mới và sau case cuối cùng, Corestra đợi cho hết thời gian đó (dòng trạng thái ghi rõ đang đợi case nào), vì các case khác được so với nó.

## 5. Tự viết scenario

Ở trang Library, **Edit** mở trình sửa. Dòng **Used by** cho biết bài test nào của project sẽ theo thay đổi đó. Mọi thay đổi tự lưu, Ctrl+Z hoàn tác. Khi lưu không được, dòng đỏ **Not saved: …** nêu lý do kèm nút **Retry** cho tới khi lưu được. Function đã xoá hiện là `tên (removed)` cho tới khi bạn chọn cái khác. Từ 15 scenario trở lên, danh sách có ô lọc.

| Bước | Tạo case |
| --- | --- |
| **Call a function** | Gọi dưới tên bạn, người kia hoặc một [người có tên](#những-người-có-tên); có thể đặt [**Must be accepted**](#phải-được-chấp-nhận), **Must be refused** hoặc **At most…** lần được chấp nhận, một [tên riêng](#đặt-tên-cho-một-lệnh-gọi), và trong **Repeat** là [phải bị chặn sau mấy lần](#phải-bị-chặn-sau-mấy-lần-thử) |
| **Repeat** / **Repeat at the same time** | Gọi lần lượt (tối đa 200) hoặc cùng lúc (tối đa 30) |
| **Different calls at the same time** | Nhiều lệnh *khác nhau* đi cùng lúc, ví dụ rút tiền và chuyển tiền trên cùng một số dư; mỗi lệnh có người gửi và giá trị riêng. Ghi **At most…** bao nhiêu lệnh được chấp nhận, hoặc thêm một điều phải đúng về giá trị: hai request khác nhau cùng được nhận chưa chắc đã sai |
| **For each value** | Mỗi giá trị một case: danh sách, khoảng `1000..1400 step 25`, `rounding(1000, 25200, 0.01)`, hoặc bộ có sẵn. Dán nhiều dòng: mỗi dòng là một giá trị, kể cả khi trong dòng có dấu phẩy. Xem [Bộ giá trị](#bộ-giá-trị) |
| **Every order** | Mỗi thứ tự của các bước bên trong một case, dài tối đa 6 |
| **Change the flow of …** | Mỗi thay đổi một case: **Skip**, **Repeat**, **Again later**, **Swap**, **Borrow** (dùng giá trị của lần chạy khác), **Other person** |

### Những người có tên

Bạn (**Me**) và người kia (**Other**) luôn có sẵn. Khi việc cần thử có nhiều vai, bấm **+ Person** ở dòng **People** và đặt tên theo vai, ví dụ `maker`, `checker`. Từ đó, chỗ nào chọn được **Me | Other** thì cũng chọn được người đó: lệnh gọi, giá trị cần đọc, và điều phải đúng "*maker* must be refused" (lần gọi cuối dưới tên người đó phải bị từ chối).

- Kịch bản chỉ giữ tên và mô tả. Ai là `maker` thì mỗi bài test chọn ở **Run as**.
- Đổi tên thì mọi chỗ dùng tên đó, kể cả lựa chọn trong các bài test của project này, đổi theo. Xoá một người đang được dùng thì Corestra hỏi trước; chỗ đang dùng hiện `tên (removed)` cho tới khi bạn chọn người khác.
- **Test this flow…** lấy lại người đã chọn cho cùng tên trong bài test khác của cùng flow. Nếu các bài test đó chọn khác nhau thì để trống cho bạn chọn.

### Phải được chấp nhận

Đặt **Must be accepted** cho lệnh gọi chuẩn bị (tạo yêu cầu) và cho lệnh gọi chứng tỏ request chạy được. Nếu lệnh đó không được nhận, case là **No verdict** và nêu tên nó, thay vì để các lần bị từ chối phía sau trông như đã được bảo vệ. Nếu trong case đó vẫn có một điều phải đúng bị phá thì case vẫn là **Rule broken**. Dấu này cũng nói rằng lệnh gọi chỉ để chuẩn bị: rule "khi server chấp nhận" (ví dụ số dư phải đổi) nhìn vào các lệnh gọi còn lại. Không đánh dấu mà chỉ lệnh chuẩn bị được nhận thì case là **Check** hoặc **No verdict**, vì Corestra không đoán lệnh nào phải làm giá trị thay đổi.

Không dùng cùng lúc với **Must be refused**, **At most…**, **Must be blocked after refused tries** và **An ended session counts as refused**.

### Khi nào "bị từ chối" là bằng chứng

Server có thể từ chối vì lý do khác: chức năng đang đóng với mọi người, sai session, request hỏng. Vì vậy một case chỉ **OK** nhờ bị từ chối khi trong cùng lần chạy đã có một lần gọi function đó được nhận, của bất kỳ ai. Không có thì case là **Check** và nói cần thêm lệnh gọi nào.

- Với 404 và 410, lần được nhận phải có cùng giá trị: một đối tượng khác không chứng tỏ gì, vì đối tượng này có thể không còn.
- **Change the flow** không cần thêm gì: **Normal run** đã là lần được nhận.
- Dùng một đối tượng *riêng* cho lần được nhận, để lần thử không làm hỏng nó.

### Đặt tên cho một lệnh gọi

Bình thường `{{create_order.id}}` là kết quả của lần gọi `create_order` gần nhất. Cần hai đơn cùng lúc thì điền **Name** ở từng lệnh gọi, ví dụ `a` và `b`: các bước sau đọc `{{a.id}}` và `{{b.id}}`, ví dụ để trộn id của đơn này với mã của đơn kia. Lệnh gọi có tên không ghi vào `{{create_order.id}}`.

- Trong **Repeat**, tên giữ kết quả của vòng cuối. Trong **At the same time**: của lệnh được chấp nhận sau cùng. Trong **Every order**: của lần dùng gần nhất trước bước đó. Dòng dưới ô **Name** nói rõ điều này.
- Đổi tên thì mọi chỗ đang đọc nó đổi theo. Tên trùng với function, input, giá trị đang thử hoặc lệnh gọi khác thì không được lưu.
- Tên gồm chữ cái a-z, số, `-`, `_`, không bắt đầu bằng số. Không dùng được: `normal`, `auth`, `credentials`, `data`, `profile`, `request`, `response`, `runtime`, `session`, `totp`.

### Giá trị được tính

`{{balance.value}} + 1` được tính rồi mới gửi. Dùng được ở giá trị của lệnh gọi, danh sách **For each value**, input, số lần lặp và giới hạn. `balance` phải được gọi trước đó trong cùng case.

Danh sách **For each value** được đọc trước khi gửi bất cứ gì, nên chỉ dùng được input và giá trị của danh sách bên ngoài, không dùng được kết quả của một lệnh gọi. Muốn thử "hơn số dư 1 đồng" thì ghi `{{balance.value}} + 1` thẳng vào giá trị của lệnh gọi.

- Cả ô phải là phép tính: số, `{{…}}`, `+ - * /`, ngoặc đơn, `round(phép tính, số chữ số)`. Cần ít nhất một `{{…}}` và ít nhất một dấu có khoảng trắng ở **hai bên**. Vì vậy `{{a}}-{{b}}`, ngày tháng, số điện thoại vẫn là chữ. Trong ngoặc kép ở danh sách **For each value** cũng là chữ. Đó là cách gửi nguyên văn một câu như `{{ho}} - {{ten}}`: tạo danh sách một giá trị `"{{ho}} - {{ten}}"` rồi dùng giá trị đó trong lệnh gọi.
- `+ - *` chính xác tuyệt đối; kết quả của phép tính có `/` được làm tròn tới 10 chữ số sau dấu chấm. Số thập phân viết bằng dấu chấm.
- Giá trị không chắc chắn là một con số (`1,234`, `950.000` không có đơn vị, `007`, chữ, rỗng), hoặc chia cho 0: Corestra không đoán. Request không được gửi, case là **No verdict** và lý do nêu tên giá trị đó. Nếu giá trị ấy là input thì bài test báo trước khi chạy.
- Kết quả ghi số đã gửi và cách tính: `amount = 101, calculated as {{balance.value}} + 1 (100 + 1)`.
- Ô trông như phép tính nhưng không được tính (`{{amount}}*2`) có dòng nhắc màu cam: nó được gửi đúng như chữ đó. Kết quả của case cũng ghi điều đó. Nếu mọi `{{…}}` trong đó là số (`{{a}}+1`, `{{a}} + 0,01`, `{{a}}*-1`, kể cả khi nó nằm trong input hoặc danh sách) thì case là **No verdict**, trừ khi có rule bị phá: server có thể chỉ chê chữ đó, hoặc đọc nó thành số khác. Hai đầu của một khoảng `1..10` không tính được: hãy tạo một input chứa phép tính.

### Phải bị chặn sau mấy lần thử

Để thử đoán OTP, coupon, mật khẩu: đặt lệnh gọi trong **Repeat**, bật **Must be blocked after refused tries**, ghi số lần bị từ chối được phép (N). **Bị chặn** là status 429 hoặc 423, hoặc câu trả lời của request quyết định có chứa chữ bạn ghi ở **Or it contains** (không phân biệt hoa thường).

| Điều xảy ra trong một case | Kết quả |
| --- | --- |
| Bị chặn sau nhiều nhất N lần bị từ chối | **OK**, nêu lần thử thứ mấy |
| Hơn N lần bị từ chối mà không bị chặn, chặn muộn hơn, hoặc chặn rồi lại nhận tiếp | **Check**: server có thể chặn mà không nói. Thử xem mã đúng còn dùng được không |
| Bị chặn ngay lần đầu, không đủ số lần thử, mất session, câu trả lời không rõ (ví dụ 503), kể cả sau khi đã bị chặn | **No verdict** kèm lý do |
| Một lần thử được chấp nhận | Do **Accepted** của lệnh gọi đó đánh giá. Đếm lại từ đầu |

- Phải lặp nhiều hơn N lần. **For each value** không tính: mỗi giá trị là một case, chỉ có một lần thử. Không dùng được với **At the same time**, **Every order**, **Change the flow**.
- Sau khi đã bị chặn, việc các lệnh gọi *khác* bị từ chối không chứng minh gì nữa, vì có thể vẫn là lệnh chặn đó: **No verdict**, cho tới khi lệnh đó được chấp nhận lại. Vì vậy nên để riêng một scenario.
- Nếu server trả 401 cho mã sai, hãy tạo Answer rule nói 401 đó là từ chối; nếu không Corestra hiểu là mất session và đăng nhập lại.
- Nếu server trả 200 cho mã sai (lỗi chỉ nằm trong body), cũng cần Answer rule trước; nếu không mọi lần thử đều tính là được chấp nhận.
- Chỉ request quyết định của lệnh gọi mới tính là bị chặn. Một bước khác trả 429 (ví dụ bước gửi lại SMS) được ghi chú, không tính là lệnh chặn. Nếu vì vậy mà request quyết định không được gửi thì case là **No verdict**. Nếu chính bước bị dừng đó mới là bước kiểm tra mã, hãy chọn nó ở **Step that decides**. Nếu chỉ muốn thử request quyết định, hãy cho function bắt đầu từ đó (**Steps from … to …**).
- Đăng nhập lại giữa chừng thì đếm lại từ đầu. Nếu cộng cả các lần trước đó mà vượt N thì là **No verdict**: server có thể đếm theo tài khoản.
- Câu trả lời 2xx chứa chữ ở **Or it contains** (ví dụ `"locked": false`) không tính là bị chặn: case là **No verdict** cho tới khi bạn nói nó nghĩa là gì.
- Giới hạn số SMS là chuyện khác: request được *chấp nhận* cho tới giới hạn, nên dùng **At most…**.

### Bộ giá trị

Mọi ô danh sách dùng chung một khung, có hai nguồn: **Typed or a file** và **A function**. Trong bài test, danh sách ngắn gõ thẳng vào ô; **List…** mở khung đầy đủ. Danh sách dài hiện là một nút ghi số giá trị.

**Gõ hoặc nạp file.** Ngăn cách bằng dấu phẩy hoặc xuống dòng. File `.txt`, `.csv` hoặc một mảng JSON được chép vào danh sách: mỗi dòng (hoặc mỗi phần tử) là một giá trị, dòng trùng được bỏ và khung nói đã bỏ bao nhiêu. Corestra không đọc lại file sau đó. Danh sách nằm trong scenario thì đi theo file scenario khi bạn chia sẻ. **Insert ▾** chèn bộ có sẵn (**Broken numbers**, **Broken ids**, **Odd texts**, **Broken dates**, **Other JSON types**) thành chữ để bạn sửa. Dòng dưới ô đếm số giá trị, hoặc nói vì sao danh sách không đọc được.

| Viết | Được gửi |
| --- | --- |
| `null`, `true`, `[]`, `{"a": 1}` | Trong body JSON: đúng kiểu đó. Trong form, URL, header: là chữ |
| `"null"`, `"5"` | Luôn là chữ, kể cả khi field đang chứa số |
| `5`, `1e999` | Số nếu field đang chứa số, chữ nếu field đang chứa chữ |
| `NaN`, `Infinity` | Chữ: JSON không có hai số này |
| `""` | Chữ rỗng |
| `"1,000"`, `'nói "hi"'` | Một giá trị có dấu phẩy hoặc ngoặc kép |
| `"""nói "hi", it's"""` | Có cả hai loại ngoặc: đặt trong ba dấu ngoặc mỗi bên |
| `long(5000)` | Chữ dài 5.000 ký tự |

**Lấy từ một function.** Chọn function và kết quả của nó, ví dụ `list_orders.ids`, đọc dưới tên ai, và lấy nhiều nhất bao nhiêu giá trị. Danh sách được đọc lại mỗi lần chạy, trước case đầu tiên. **Read now** gửi request một lần để xem trước. Đọc không được, hoặc danh sách rỗng, thì bài test dừng và nói lý do, không có case nào OK. Viết bằng chữ: `each(list_orders.ids as other up to 200)`. Function được gọi ở đây không nhận tham số: mọi thứ đi như lúc capture.

**Cặp giá trị.** Đặt tên có dấu phẩy ở **Name**, ví dụ `user, password`: mỗi *dòng* của danh sách là một cặp `alice, Winter26!`, và các bước bên trong dùng `{{user}}` với `{{password}}`. Dòng thiếu hoặc thừa phần thì bài test chưa chạy được và nói đó là dòng nào.

**Tất cả trong một case.** Bật **All of them in one case** khi các giá trị phải đi lần lượt trong cùng một case, ví dụ ba mã giảm giá trên một đơn. Bình thường mỗi giá trị là một case riêng.

Muốn gửi đúng chữ `{{name}}` thì viết `\{{name}}` trong danh sách. Giá trị đọc từ function luôn được gửi y như server trả về, kể cả khi có `{{…}}`.

**Tham số không được đưa giá trị** được gửi như lúc bắt request. Dòng ước lượng và lý do của case nói rõ điều đó, ví dụ "pay as other is sent with otp as captured, 123456". Nếu danh sách được đọc bằng tài khoản người khác mà function còn mang giá trị lúc bắt của bạn, các giá trị đó có thể không phải của họ: rule bị phá chỉ là **Check**.

Tối đa 10.000 giá trị cho một danh sách và 10.000 case cho một lần chạy.

Server trả `500` cho một giá trị đang thử thì case là **Check** (server không xử lý được giá trị đó), không phải **No verdict**. `502`, `503`, `504` vẫn là không rõ.

**Skip** một bước cho ra giá trị thì có thêm case: các request sau được gửi không có field đó, và gửi với field rỗng.

**Điều phải đúng** (**Must always hold**): giá trị không được tăng, không được giảm, không được thành một chữ nào đó, người này được bao nhiêu thì người kia mất bấy nhiêu, giống lần chạy bình thường, hoặc người kia (hay một người có tên) phải bị từ chối. Có thể chỉ xét khi server chấp nhận, hoặc chỉ khi server từ chối.

### Chỉ quan sát, chưa có luật

Không phải lúc nào cũng biết trước điều gì phải đúng. Bài test không có rule nào (không **Must always hold**, không lệnh gọi nào có **Must be refused** hay **At most…**) vẫn chạy được: mỗi case ghi **Observed** cùng câu trả lời của nó. Observed không phải là OK, và không bao giờ là lỗi. Dùng bảng kết quả để lọc và sắp xếp, tìm câu trả lời khác thường, rồi mới thêm luật và chạy lại.

## 6. Chạy với nhiều giá trị

### Từ một request trong Repeater

Bôi đen giá trị cần thay trong Repeater, chuột phải, **Corestra › Run with many values…**. Không bôi đen thì chọn chỗ trong danh sách.

| Dòng | Nghĩa |
| --- | --- |
| **Run as** | Người mà request đang gửi dưới tên, chọn sẵn |
| **For each** | Chỗ được thay. Bôi đen một *phần* của giá trị (`2024` trong `report-2024.pdf`) thì chỉ phần đó thay đổi, và giá trị được đặt vào đúng như bạn gõ, không mã hoá. Method và phiên bản HTTP không thay được |
| **Values** | Gõ, nạp file, hoặc một function |
| **Before each**, **After each** | Lấy sẵn từ các header `X-Corestra-Before` và `X-Corestra-After` của request; thêm hoặc bỏ được. Lời gọi trước mà không được nhận thì case đó là **No verdict** |
| **Put … into …** | Hiện ra khi một lời gọi trước trả về kết quả: đặt kết quả đó vào một chỗ của request, ví dụ id của đơn vừa tạo vào đường dẫn. Nhờ vậy mỗi case dùng một đơn mới |
| **Check** | **Only observe** (mặc định), **Must be refused**, hoặc **A value must hold**: ví dụ `balance.value` thay đổi đúng 0. Rule chỉ kiểm tra khi request được nhận: một giá trị bị từ chối mà không làm gì thay đổi là OK |

Dòng cuối nói sẽ có bao nhiêu case, khoảng bao nhiêu request và bao lâu. **Run N cases** chạy luôn; **Prepare only** chỉ tạo. Kết quả là một bài test bình thường trong **Scenarios**, một function, và một flow trong nhóm **From Repeater** của Manual Testing. Sau **Prepare only**, **Undo** bỏ cả ba; đã chạy thì chúng ở lại cùng kết quả, xoá bài test và flow nếu không cần. Library không đổi. Muốn sửa: mở bài test, **Change what it runs…**.

### Trong một lần chạy dài

- **Gọi đối chứng.** Danh sách từ hơn 50 case: cứ 50 case, nếu có lần bị từ chối hoặc lỗi, Corestra chạy lại một case đã được nhận trước đó, hiện ở dòng **After 50 cases: …**. Nếu lần này cũng bị từ chối, session, tài khoản hoặc dữ liệu đã hỏng ở đâu đó giữa hai lần đối chứng: các lần từ chối trong đoạn đó không còn là bằng chứng, và lần chạy dừng lại ở đó.
- **Chạy lại giá trị bị báo lỗi.** Bật **Run a broken rule once more** ở **More** (tự bật khi danh sách tạo hơn 50 case). Giá trị vi phạm được chạy thêm một lần riêng. Vẫn sai thì **Rule broken**, ghi "Broken again when run once more". Lần sau lại đúng thì là **Check**, vì một trong hai lần do chuyện khác gây ra. Lần sau không có câu trả lời rõ ràng thì kết quả đầu được giữ, kèm lý do vì sao chưa kiểm tra lại được. Chỉ 50 vi phạm đầu tiên được chạy lại; các vi phạm sau ghi rõ là chưa được chạy lại.
- **Stop after** cho tối đa 50.000 request. Request throttle của project vẫn áp dụng.
- **Chạy chậm qua HTTP/1?** Với kết nối keep-alive, Burp có thể mất khoảng một giây cho mỗi request. Thêm header `Connection: close` vào request thì danh sách dài chạy nhanh hơn nhiều.
- Trong lúc chạy vẫn xem, lọc và sắp xếp được các dòng đã có.

### Khi nào vẫn nên dùng Intruder

Khi chỉ cần gửi thật nhanh một request với rất nhiều payload và tự nhìn câu trả lời. Scenarios chạy lần lượt từng case, vì case sau có thể phụ thuộc case trước. Intruder cũng dùng được giá trị mới trước mỗi request: bật **Auto trigger** cho bước tạo giá trị đó trong Flowise. Hoặc gửi request có header `X-Corestra-Before` sang Intruder: hàm chạy một lần cho mỗi payload ([Gọi hàm](CALL_FUNCTIONS.md#trong-intruder)).

## 7. Đọc kết quả

| Kết quả | Nghĩa |
| --- | --- |
| **Rule broken** | Một điều phải đúng đã sai. Có lý do và giá trị trước/sau |
| **Check** | Server chấp nhận một việc mà chỉ bạn biết có được phép hay không. Bấm **This must be refused** thì từ lần sau, chấp nhận việc đó là **Rule broken** trong bài test này. Nếu app được phép làm vậy thì bấm **Allowed here…** |
| **No verdict** | Không đủ bằng chứng. Lý do nói thiếu gì. Không bao giờ được tính là OK |
| **Observed** | Bài test không có luật nào: chỉ ghi lại điều đã xảy ra |
| **OK** | Server từ chối một request mà nó nhận ở chỗ khác trong lần chạy này ([vì sao](#khi-nào-bị-từ-chối-là-bằng-chứng)), hoặc các giá trị cho thấy không có gì sai |

**No verdict** xuất hiện khi, ví dụ:

- không đọc được câu trả lời hoặc giá trị;
- một lệnh gọi **Must be accepted** không được nhận;
- request bị từ chối nhưng đi ra mà không có cookie session, hoặc mang token CSRF mà người này chưa từng nhận;
- gửi cùng lúc, chỉ một request được nhận, còn lại bị từ chối vì token CSRF dùng một lần đã được dùng: server chặn token, chưa chắc đã chặn việc làm hai lần (409 vẫn được coi là từ chối thật);
- một request riêng lẻ bị từ chối khi nó mang lại token CSRF đã gửi một lần: có thể server chỉ nhận token đúng một lần. Điều này không áp dụng khi trang vẫn hiện lại token đó, hoặc khi server đã nhận lại nó ở một request thay đổi dữ liệu;
- request bị từ chối mang một giá trị chỉ dùng được một lần (token của form, `Idempotency-Key`, nonce) mà một request đã được nhận cũng đã gửi: có thể server chỉ từ chối vì giá trị đó. Lý do nêu tên field và cách để mỗi request có giá trị mới. Giá trị do chính scenario đưa vào thì không tính (gửi lại là cố ý), id chỉ để theo dõi như `X-Correlation-Id` cũng không; `X-Request-Id` chỉ được ghi chú;
- gửi cùng lúc khi session hết hạn mà chỉ đăng nhập lại được một trong hai người: các request không được gửi lại, lý do ghi rõ ai không đăng nhập được;
- gửi cùng lúc mà bước chuẩn bị của một số lệnh (ví dụ tạo đơn) đã bị từ chối: các lệnh đó không có cơ hội lọt, nên không kết luận được gì về race;
- gửi cùng lúc mà tất cả đều bị từ chối: chưa thấy được có thể lọt hơn một request hay không (trừ khi chính scenario yêu cầu phải bị từ chối);
- số có dấu chấm không rõ nghĩa (mục 8), hoặc một phép tính cần một giá trị không chắc chắn là số;
- một lệnh gọi bị từ chối sau khi một lệnh khác đã bị chặn vì thử quá nhiều lần.

Trong danh sách bài test, **Partly checked** nghĩa là các case đều OK nhưng có điều phải đúng không được kiểm tra vì một function đang để **Not used**.

**Bảng kết quả.** Mỗi danh sách có một cột riêng với giá trị đã thử, rồi tới **Answer** (status của request quyết định), **Result**, và **What happened**. Bấm tiêu đề cột để sắp xếp, bấm lần thứ ba để về thứ tự ban đầu, phát hiện nặng nhất ở trên. Từ 15 case trở lên có ô lọc (tìm trong giá trị, câu trả lời, lý do) và các chip câu trả lời, ví dụ `200 · 3`, `403 · 4,938`. Chuột phải:

- **New test with these N values…** tạo bài test mới, giống bài này nhưng chỉ còn các giá trị đang chọn. Bài test cũ và Library không đổi.
- **Copy values** chép các giá trị, mỗi dòng một giá trị. **Save as CSV…** ghi các dòng đang hiện.

Danh sách lấy từ function có một dòng phía trên bảng: bao nhiêu giá trị, bao nhiêu cái mới hoặc đã mất so với lần chạy trước. **Show list** xem lại chúng. **Keep these values** thay function bằng đúng các giá trị đó, để lần sau chạy lại y như vậy.

Bộ lọc: **All | Findings | Changed | Allowed**. **Findings** là mọi case không OK, **Changed** là khác lần chạy trước, **Allowed** là các case bạn đã cho phép. Chuột phải một case: chạy lại, **This must be refused**, **Allowed here…**, **Open in Manual Testing…**, **Send to Repeater**, **Add to Organizer**, **Create Burp issue…** (bản Professional), chép báo cáo Markdown. **Save report…** ghi mọi case ra file Markdown. Corestra không tự tạo Burp issue.

**Allowed here…** dành cho một **Check** hoặc **Rule broken** mà bạn đã xem và thấy đúng với app này. Bạn có thể ghi lý do. Từ đó, đúng phát hiện ấy là **OK · allowed**, kèm "Allowed by you: lý do".

- Case đó mà tìm ra điều khác (điều kiện khác bị phá, số tiền thay đổi khác đi, người kia đọc được thêm trường) thì vẫn được báo như cũ, kèm câu "You allowed …".
- **No verdict** không cho phép được. Nếu bỏ phát hiện đi mà case vẫn thiếu bằng chứng thì nó thành **No verdict**, không thành OK.
- Số case được cho phép luôn hiện cạnh ngày chạy và có trong báo cáo. **No longer allowed** bỏ cho phép.
- Đổi giá trị của một input thì phát hiện được coi là khác: cho phép với số tiền 1 không có nghĩa là cho phép với 1.000.000.
- Việc cho phép chỉ lưu trong bài test này, không ghi vào file scenario. Với **For each value**, một lần cho phép áp dụng cho mọi giá trị có cùng phát hiện.
- Kết quả của phiên bản cũ phải chạy lại trước khi cho phép.

**Chọn nhiều case** bằng Ctrl, Shift hoặc Ctrl+A rồi chuột phải: chạy lại các case đã chọn (một lần chạy, theo thứ tự của Plan, có **Normal run** để so sánh), cho phép, chép. Lệnh nào chỉ làm được với từng case thì menu ghi rõ.

**Vs normal run** (cạnh **Request** và **Response**) so câu trả lời của bước đang chọn với chính bước đó ở lần chạy bình thường có cùng giá trị. Các trường luôn thay đổi được bỏ qua theo ignore rules của **Manual Testing › Compare** và danh sách **Project › Ignored fields**. Câu trả lời dài chỉ được so 2.000 trường đầu, và tab nói rõ điều đó. Nếu không có gì để so (ví dụ mở lại project: chỉ request của case không OK được lưu), tab nói lý do; hãy chạy lại case.

**Open in Manual Testing…** tạo một flow mới gồm các bước đúng như case đã gửi: bước bị bỏ vẫn còn nhưng đang tắt, bước lặp có hai lần, thứ tự đã đổi. Giá trị của case nằm trong **Variables**, mỗi người là một actor, các rule extract/inject và If/Then được giữ. Không có gì được gửi và không flow nào bị ghi đè. Một cửa sổ nói những gì flow này không làm giống case, ví dụ gửi cùng lúc hoặc function **Reset**. Flow được tạo từ kịch bản và cài đặt hiện tại; nếu chúng đã đổi sau lần chạy thì cửa sổ đó cũng nói.

## 8. Cách đọc số tiền

| Trong response | Được đọc là |
| --- | --- |
| `950.000 đ`, `950.000 VND`, `Rp950.000` | 950000 |
| `KWD 12.500` (tiền có ba số lẻ) | 12.5 |
| `1.234,56 €` | 1234.56 |
| `950.00 €` | 950 |
| `950.000 €`, `$1.250`, `1.250 BTC` | Không rõ: dấu chấm có thể tách hàng nghìn hoặc phần thập phân → **No verdict** kèm lý do. Nếu lần đọc đầu tiên đã không rõ, lần chạy dừng trước case đầu |
| `1.200`, không có đơn vị | 1.2. Nếu giá trị đọc trước đó cho thấy dấu chấm tách hàng nghìn (`1.050.000`) thì `950.000` được đọc là 950000 |

Giới hạn bạn gõ được đọc giống số tiền: khi tiền dùng dấu chấm tách hàng nghìn, `-100.000` là -100000. Khi `950.000` không có đơn vị mà giới hạn từ 1000 trở lên, kết quả là **No verdict**, vì có thể dấu chấm tách hàng nghìn. `950.000` đứng cạnh một số nguyên trần dưới 1000 (`0`, `751`) thì không rõ là kiểu nào: **No verdict**. Nếu dấu chấm đúng là phần thập phân, viết giới hạn là `-1000.0`.

Khi giá trị được đọc khác với chữ trên màn hình, Corestra ghi thêm `(read as …)`. Hãy nhìn chỗ đó trước khi tin một kết quả về tiền. Nếu số không rõ, chọn một field khác trong response, ví dụ số thô trong JSON.

## 9. Answer rules: server trả 200 nhưng nghĩa là từ chối

Không có rule thì Corestra đọc status:

| Status | Đọc là |
| --- | --- |
| 2xx | Chấp nhận |
| 401, hoặc redirect về trang login | Mất session |
| 408, 425, 429, 3xx khác, 5xx | Không rõ |
| 4xx khác | Từ chối |

Nhiều server luôn trả 200 và để kết quả trong body, ví dụ `{"code":"E409"}`. **Project › Answer rules** nói cho Corestra cách đọc: **Host** (không ghi port = mọi port), path tuỳ chọn (regex; khớp dài nhất thắng), điều kiện **Accepted when** và **Refused when**, và JSON path của câu server nói. Trong một nhóm điều kiện là AND, giữa các nhóm là OR. Response không khớp bên nào, hoặc khớp cả hai, là không rõ. Với 401, 429, 3xx và 5xx, rule chỉ có tác dụng khi nhóm điều kiện ghi rõ status.

Cách nhanh hơn: chuột phải một request trong kết quả Scenarios, trong view Functions hoặc trong Results của Access Testing → **What does this answer mean?…**. Hộp thoại thử rule ngay trên response đó.

**Thanh câu hỏi.** Sau một lần chạy trong Flowise, Manual Testing hoặc Scenarios, Corestra hỏi một câu dưới toolbar khi một host có ít nhất ba câu trả lời đều 200 và body JSON có field kiểu mã kết quả (`code`, `resultCode`, `success`…):

- **Use it**: dùng cách đọc được gợi ý.
- **HTTP status is enough**: chỉ nhìn status, không hỏi lại cho host đó.
- **Leave it unclear**: hiện thay nút trên khi mới chỉ biết giá trị nào là chấp nhận.
- **Edit…**: sửa trước khi lưu.

Trả lời không gửi gì và không đổi traffic; lần chạy cuối được đọc lại. Riêng kết quả Scenarios đang hiện thì phải bấm Test lại.

Rule được dùng ở:

- **Scenarios**: chấp nhận hay từ chối.
- **Access Testing**: sau Evaluation Profile và trước status; 2xx không rõ thành **Review**. Race đếm số request được chấp nhận theo rule.
- **Flowise, Manual Testing**: dòng trạng thái nêu bước bị từ chối.
- **Shadow replay**: thêm chữ cạnh ký hiệu, không phải verdict.

Flow, If/Then và error strategy không đọc rule này.

## 10. "Send a new one each time?"

Nhiều app gắn vào mỗi request một id riêng (`X-Request-Id`, idempotency key, nonce…). Gửi lại id cũ thì server có thể từ chối, và bạn tưởng đó là bảo vệ thật.

Khi ít nhất hai request của flow có cùng field như vậy với giá trị khác nhau, và không response nào đã lưu cho ra giá trị đó, Corestra hỏi lúc capture vào Flowise/Manual Testing, lúc thêm bước, và trong **Analyze & apply rules…**:

- **New one each time**: thêm một inject rule cho mỗi request để tạo giá trị mới mỗi lần gửi (trong Manual Testing là placeholder `{{runtime.*}}`).
- **Send as captured**: giữ nguyên. Không hỏi lại cho flow đó tới khi đóng Burp, trừ khi bạn chạy **Analyze & apply rules…**.

Nếu request có thứ giống chữ ký, Corestra cảnh báo: đổi id có thể làm chữ ký sai.

## 11. Lưu ở đâu, chia sẻ thế nào

- Mỗi scenario là một file `.yaml` trong thư mục `Corestra/scenarios` ở home của bạn. Thư mục con là một nhóm (sâu tối đa 3 cấp).
- **Scenario folder…** chọn thư mục khác, ví dụ một repo Git dùng chung. **Reload from disk** đọc lại. Nếu file đã đổi ở ngoài, Corestra hỏi giữ bản nào.
- **Export file…** và **Import file…** chuyển từng scenario. File không chứa host, tài khoản hay token, nhưng có tên và giá trị bạn tự gõ vào: xem lại trước khi gửi cho người khác.
- Bài test, function và answer rules nằm trong project Burp, đi theo project export/import (dòng **Scenario tests and functions, answer rules, compare ignore rules and retest baselines**). File scenario không nằm trong đó, nhưng mỗi bài test đã chạy hoặc vừa tạo mang theo bản kịch bản của nó, nên vẫn chạy được ở máy khác.
- Lần chạy cuối của mỗi bài test lưu trong project, chỉ kèm request của case không OK. Nó, và lựa chọn **HTTP status is enough**, không được export.

## 12. Giới hạn và những việc không làm

- Tối đa 10.000 case và 50.000 request mỗi lần chạy, 30 request cùng lúc, 10.000 giá trị cho một danh sách, 256 KB cho một file scenario.
- **Gửi cùng lúc** nghĩa là gần nhau hết mức Burp làm được: Burp giữ đoạn cuối của mọi request rồi thả cùng lúc, nên chúng thường tới server cách nhau khoảng một phần nghìn giây (HTTP/2 gửi trên một kết nối, HTTP/1 mỗi request một kết nối). Không ai bảo đảm được đúng cùng một thời điểm. Khi không gửi được thành một loạt, các request đi sát nhau từng cái một và kết quả ghi cảnh báo.
- **Change the flow** chỉ dùng một lần trong một scenario, không cùng lúc với **At the same time** hay **Every order**.
- Corestra không tự đoán nghiệp vụ: bạn phải nói điều gì luôn đúng. OK chỉ có nghĩa là các case đã chạy không cho thấy vi phạm.
- Khi server trả lời người kia, lý do của case so câu trả lời đó với câu của bạn trong lần chạy bình thường. Field trong **Project > Ignored fields** không tính khi so, và lý do ghi rõ, ví dụ `2 fields ignored (1 everywhere): serverTime, node`. Danh sách này không bao giờ đổi kết luận của case.
- Corestra không tự dọn dữ liệu sau khi chạy. Dùng **Reset** nếu case trước làm ảnh hưởng case sau, hoặc một [function gồm nhiều bước](STEP_FUNCTIONS.md) có phần **Always at the end**.
- Người khác dùng chung tài khoản có thể làm giá trị thay đổi. Chạy lại case trước khi báo cáo.
