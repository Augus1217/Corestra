# Gọi hàm trước và sau một request (Repeater, Intruder)

Một request thử trong Repeater thường cần chuẩn bị trước (tạo đơn mới) và dọn dẹp sau (hoàn tiền, huỷ đơn). Thay vì tự
chạy từng bước, ghi vào request header gọi **hàm** của project. Hàm là một flow Flowise hoặc Manual Testing đã được đặt tên ở
view **Functions** trên thanh icon, mở được từ mọi tab (xem [Scenarios](SCENARIOS.md)); nó cũng có thể chỉ là vài bước liền nhau của flow (**Steps from … to …**), hoặc [nhiều function ghép lại](STEP_FUNCTIONS.md): chỉ cần một header cho cả chuỗi chuẩn bị.

```
POST /pay HTTP/2
Host: shop.test
X-Corestra-Before: k7f2 order = create_order {"amount": 5}
X-Corestra-After: k7f2 undo = refund {"order": "{{order.id}}", "payment": "{{response.json.data.paymentId}}"}

{"order": "{{order.id}}"}
```

Response trong Repeater có thêm một header, body giữ nguyên:

```
X-Corestra-Result: {"order.id": "1042", "undo": "done", "undo.status": "refunded"}
```

Mỗi lần nhấn **Send**, các hàm chạy lại từ đầu và gửi request thật tới target.

## Thêm một lời gọi

Trong ô request của Repeater: chuột phải → **Extensions > Corestra** →

- **Call a function before sending…**: chạy trước khi request được gửi;
- **Call a function after the response…**: chạy khi đã có response.

Chọn hàm, đặt tên cho lời gọi, điền tham số rồi nhấn **Write the header**. Danh sách **Values you can use** cho biết các giá trị
dùng được kèm giá trị hiện có: nhấp một dòng để chèn vào chỗ con trỏ. Gửi request một lần trước thì danh sách có luôn các trường của response.

Ô tham số để trống = không ghi vào lời gọi: chữ mờ trong ô cho biết cái gì sẽ được gửi, ví dụ *as captured, 5*. Muốn gửi giá trị rỗng thì gõ `""`.

Request đã có lời gọi thì ô **Call** cho chọn lời gọi cũ để sửa; đặt con trỏ ở dòng header nào thì form mở đúng lời gọi đó. Header cũng gõ tay được.

## Cú pháp

`X-Corestra-Before: <khoá> <tên> = <hàm> {tham số dạng JSON}`

| Phần | Ý nghĩa |
| --- | --- |
| Khoá | Mã của project, do menu ghi. Nhờ nó, một request nhận từ người khác hoặc từ trang web không tự gọi được hàm của bạn |
| Tên | Chữ cái đầu, sau đó chữ, số, `_`; mỗi lời gọi một tên. Không dùng: `request`, `response`, `auth`, `credentials`, `session`, `runtime`, `profile`, `totp`, `pkce`, `data`, `csrf` |
| Hàm | Đúng tên trong **Functions**, mỗi tên chỉ dùng cho một hàm. Tên có dấu được ghi dạng `\u1ea1` vì header chỉ nhận ASCII; gõ tay thì dạng nào cũng đọc được |
| Tham số | Tham số không ghi ra thì được gửi như lúc capture. Muốn gửi giá trị rỗng thì ghi `""`. Chỉ tham số là biến của flow mà không có giá trị mặc định mới bắt buộc |

Nhiều lời gọi = nhiều header, chạy **từ trên xuống dưới**.

## Lấy giá trị

| Viết | Là gì | Dùng ở đâu |
| --- | --- | --- |
| `{{order.id}}` | Kết quả `id` của lời gọi `order` | Request (đường dẫn, header, body), các lời gọi sau nó |
| `{{request.json.amount}}` | Trường trong body JSON của request | Tham số của mọi lời gọi |
| `{{request.header.X-Trace}}` | Header của request | Tham số của mọi lời gọi |
| `{{response.json.data.id}}` | Trường trong body JSON của response | Tham số của lời gọi After |
| `{{response.header.Location}}`, `{{response.cookie.sid}}` | Header, cookie của response | Tham số của lời gọi After |
| `{{response.status}}`, `{{response.body}}` | Mã trạng thái, cả body | Tham số của lời gọi After |

Trong đường dẫn và form, viết dạng mã hoá `%7B%7Border.id%7D%7D`: giá trị được điền ở dạng percent-encoding (dấu cách thành `%20`). Dòng đầu của request có thể viết `{{order.id | urlEncode}}`; ngoài các `{{...}}` thì dấu cách trong URL phải là `%20`.

Muốn gửi nguyên văn một chuỗi trông giống lời gọi, ví dụ payload SSTI `{{config.items}}`, thêm `\` phía trước: `\{{config.items}}`. Target nhận chuỗi không có dấu `\`. Trong tham số của header cũng viết như vậy. Chuỗi như `{{7*7}}` không cần làm vậy.

Lọc thêm bằng [transform](TRANSFORMS.md): `{{response.body | jsonPath:$..id}}`, `{{order.id | trim}}`. Trong body JSON:

- `"id": "{{order.id | number}}"` gửi ra số, không có dấu nháy;
- `"note": "{{order.note | jsonEscape}}"` giữ body hợp lệ khi giá trị có dấu nháy hoặc xuống dòng.

`{{credentials.*}}`, `{{auth.*}}`, `{{session.*}}` trong **request** vẫn do Session Handler điền. Trong tham số thì không dùng được: hàm tự gửi session của nó.

## Thứ tự

1. Các lời gọi **Before**, từ trên xuống.
2. Kết quả được điền vào request.
3. Session Handler đặt session (nên chữ ký SigV4, TOTP tính trên nội dung cuối cùng).
4. Request được gửi.
5. Các lời gọi **After**, từ trên xuống, kể cả khi response là 4xx/5xx.
6. Repeater hiện response.

Hàm chạy bằng **đúng người của request**: theo `X-Corestra-User`, màu PwnFox hoặc phạm vi của Session profile. Không ai khớp, hoặc
live session đang tắt, thì gửi như trong flow (*as captured*); Log ghi rõ. Nếu giá trị vừa điền làm request thuộc về người khác
(ví dụ Session profile chọn theo đường dẫn), request bị dừng và Corestra nhắc thêm `X-Corestra-User`.

Một lời gọi được tính là **thành công** khi bước quyết định của hàm được chấp nhận: bước chọn ở **Step that decides**, nếu không chọn thì mọi bước
làm thay đổi dữ liệu (POST, PUT, PATCH, DELETE…). Flow kiểu “tìm giỏ hàng, chưa có thì tạo” dừng sớm vẫn là thành công khi đã đọc đủ kết quả. Một request GET phía sau trả 200 không che được bước chính đã bị từ chối. Kết quả hiểu theo [quy tắc trả lời](SCENARIOS.md) của project.

## Trong Intruder

Gửi request từ Repeater sang Intruder (**Ctrl+I**): các header đi theo, và các hàm chạy **một lần cho mỗi payload**. Nhờ vậy mỗi payload dùng một đơn mới, một token mới. Vị trí payload có thể nằm cả trong tham số của lời gọi: `create_order {"amount": §5§}`.

- Tab **Request** của kết quả vẫn hiện `{{order.id}}`: Burp lưu request trước khi Corestra điền. Giá trị thật nằm ở header `X-Corestra-Result` của response, và ở **Logger**.
- Lời gọi lỗi thì dòng đó là 503 của Corestra, request của payload đó không được gửi. Sắp theo **Status code** để thấy các dòng này, rồi gửi lại chúng.
- Intruder gửi nhiều request cùng lúc. Nếu hàm đọc một giá trị dùng chung, ví dụ số dư, trước và sau mỗi request, hãy chọn **Resource pool** có 1 request đồng thời, nếu không giá trị của payload này lẫn vào payload khác.
- Mỗi payload tốn thêm các request của hàm. Chúng theo request throttle của project, request của Intruder thì không.
- Muốn Corestra tự kết luận từng giá trị thì dùng **Run with many values…** ([Scenarios](SCENARIOS.md), mục 6).

## Khi có gì sai

Mọi lời gọi được kiểm tra **trước khi gửi bất cứ thứ gì**: sai tên hàm, thiếu tham số, gõ nhầm `{{...}}` ở cả phần After đều dừng ngay, chưa hàm nào chạy.

| Tình huống | Kết quả |
| --- | --- |
| Lời gọi Before lỗi, bị từ chối, không đọc được kết quả, quá 60 giây | Request **không được gửi**. Repeater hiện 503 của Corestra: hàm nào, bước nào bị từ chối, vì sao, các request hàm đã gửi, và những lời gọi đã chạy xong |
| Giá trị trả về ghép thành `{{credentials.*}}`, `{{auth.*}}`… | Request **không được gửi**: target không thể khiến Corestra điền mật khẩu hay token vào |
| Lời gọi After thiếu giá trị | `"undo": "not run: …"`, các lời gọi khác vẫn chạy, response thật vẫn hiện |
| Lời gọi After lỗi | `"undo": "failed: …"` |
| Request bị Corestra chặn (session chưa sẵn sàng…) | Lời gọi After không chạy |
| Không có response (mất kết nối, bấm Cancel) | Lời gọi After không chạy. Sau 150 giây Log có cảnh báo kèm tên các lời gọi đó, để bạn tự dọn dẹp |
| Header của project khác | 503. Mở lại lời gọi bằng menu và ghi lại |
| Gửi từ Proxy, Scanner… | 503: chỉ Repeater và Intruder gọi được hàm. Header mang khoá của project khác thì chỉ bị gỡ bỏ, kèm cảnh báo trong Log |

Các header này không bao giờ tới target. Mỗi lời gọi có một dòng trong view **Log** (khu vực Functions): ai, tham số, tham số không ghi ra (*Not given*: `amount: as captured, 5`), kết quả, các request đã gửi.

## Giới hạn

- Nút **Cancel** của Repeater không dừng được hàm đang chạy: Burp không báo việc đó cho extension. Hàm tự dừng khi xong hoặc sau 60 giây.
- **Global Retry** không gửi lại request có lời gọi hàm, để hàm không chạy hai lần. Đăng nhập lại rồi gửi lại do hết session thì vẫn có, với đúng giá trị đã điền; hàm không chạy lại.
- Request do hàm gửi không gọi thêm hàm khác qua header. Muốn gọi nhiều hàm nối nhau thì ghép chúng thành [một hàm gồm nhiều bước](STEP_FUNCTIONS.md).
- Hàm là một phần của flow mà cần giá trị của bước bị bỏ ra, hoặc bước đầu/cuối của nó đã bị xoá: request bị dừng bằng 503 kèm lý do, hàm đó không gửi gì.
- Một lời gọi chạy quá 60 giây bị dừng (hàm gồm nhiều bước: cộng thêm số giây trong **Limits** của nó); request nó đã gửi vẫn có thể đã được target xử lý. Nếu hàm bị dừng khi còn đang chờ target trả lời, 503 không liệt kê được các request đó: xem cuối **Logger** của Burp.
- Một request bị dừng giữa chừng có thể đã tạo dữ liệu ở target: phần **Already done** của 503 cho biết.
- Kết quả dài hơn 1.000 ký tự bị cắt trong `X-Corestra-Result` (có ghi rõ); giá trị điền vào request thì đủ.
