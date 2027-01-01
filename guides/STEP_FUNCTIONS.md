# Function gồm nhiều bước

Một function thường là một flow. Khi việc chuẩn bị cần nhiều flow, hoặc mỗi việc do một người khác làm, ghép các function có sẵn
thành một function mới: tạo đơn bằng Alice, duyệt bằng Dana nếu đơn đang chờ, rồi trả về mã đơn. Function đó dùng được ở mọi nơi
nhận một function: [bài test](SCENARIOS.md), **Reset**, danh sách lấy từ function, **Try once**, và
[header trong Repeater, Intruder](CALL_FUNCTIONS.md).

## Tạo

View **Functions** trên thanh icon bên phải → nút **+** → **Made of steps…**. Các function của flow phải có trước.

| Phần | Ý nghĩa |
| --- | --- |
| **Name**, **Takes** | Tên function và các giá trị nó nhận. Gõ tên rồi Enter; trong các bước viết `{{amount}}`. Giá trị mà không bước nào dùng sẽ bị báo và function không chạy, vì thử nhiều giá trị cho nó thì chẳng kiểm tra được gì |
| **Steps** | Chạy từ trên xuống. Bấm một thẻ để mở và sửa ngay tại chỗ |
| **Always at the end** | Phần dọn dẹp, ví dụ huỷ đơn vừa tạo |
| **Gives back** | Các kết quả trả về, ví dụ `id = {{order.id}}` |
| **Limits** | Số request và số giây nhiều nhất cho một lần gọi (mặc định 50 và 120, tối đa 5.000 và 300) |
| **Try once** | Chạy thử function chưa lưu. Gửi request thật |

Menu **⋯** của thẻ (hoặc chuột phải, Shift+F10): thêm điều kiện, lặp, chép, đưa lên/xuống, xoá. Xoá nhầm thì bấm **Undo**.

## Các loại bước

- **Call a function.** Mỗi lời gọi có một tên; kết quả đọc bằng `{{tên.kết quả}}`, ví dụ `{{order.id}}`. Mọi lời gọi có thêm `{{order.answer}}` (`accepted`, `refused`…) và `{{order.http-status}}` (mã HTTP). Tham số để trống được gửi như lúc capture.
- **Person** chọn ai gửi bước đó: người gọi function, hoặc một người cụ thể. Nhờ vậy một function có thể vừa tạo bằng người này vừa duyệt bằng người kia.
- **For each**: gọi các bước bên trong một lần cho mỗi giá trị của danh sách (`1, 2, 3`, `1..20`, hoặc mảng JSON mà lời gọi trước trả về).
- **Repeat until**: chạy các bước bên trong, kiểm tra điều kiện, chờ vài giây rồi lặp lại. Dùng khi server xử lý chậm.
- **Wait**: chờ một số giây, hoặc số giây mà câu trả lời đưa ra (`{{now.retryAfter}}`).

Vòng lặp luôn có số lần nhiều nhất (**At most**, tối đa 200). **Repeat until** hết số lần mà điều kiện chưa đúng thì function dừng và nói rõ, không coi như xong.

## Only if

Một bước có thể có điều kiện, ví dụ *Only if order.status = PENDING*. Có từ hai điều kiện trở lên thì chọn cần tất cả đúng hay chỉ một.

Mỗi điều kiện có **ba** kết quả: đúng, sai, hoặc **không biết**. Không biết là khi giá trị cần so không có, hoặc so lớn hơn/nhỏ hơn với một thứ không phải số. Khi đó function dừng và nêu giá trị nào thiếu, chứ không âm thầm coi là sai. Nếu giá trị có thể vắng mặt thật, dùng điều kiện *Exists* hoặc *Does not exist*.

Khi điều kiện sai, **Otherwise** quyết định:

- **Skip this step**: bỏ qua và chạy tiếp;
- **Stop, no verdict**: dừng function tại đó.

Không có nhánh "else": đặt hai bước với hai điều kiện ngược nhau thì đọc dễ hơn.

## Bước nào quyết định

Câu trả lời của một lời gọi được tính là câu trả lời của cả function. Corestra lấy lời gọi cuối cùng có thay đổi dữ liệu; muốn lời gọi khác thì bật **Its answer decides** trong menu **⋯** của nó.

Lời gọi bị từ chối thì function dừng. Nếu việc bị từ chối là bình thường, bật **Go on when it is refused** trong menu **⋯** của thẻ đó.

Các lời gọi còn lại vẫn được tính khi chấm. Một lời gọi trước đó bị từ chối, hoặc trả lời không rõ như 500, có thể mới là lý do bước quyết định bị từ chối. Khi bước quyết định bị từ chối mà số tiền vẫn thay đổi, một lời gọi khác được chấp nhận có thể đã làm việc đó. Cả hai trường hợp, case là **Check** và nêu tên lời gọi ấy. Ngoài ra, rule chấm **cả function**: *số tiền giảm đúng 5* nghĩa là mọi lời gọi bên trong cộng lại phải giảm đúng 5. Nếu lời gọi bị từ chối không quan trọng, đặt **Only if** để chỉ gọi khi cần.

Khi bước quyết định bị bỏ qua, case là **No verdict**, không bao giờ là OK; kết quả nêu giá trị nào đã khiến nó bị bỏ qua. Cuối lần chạy có dòng nhắc số case như vậy.

## Dọn dẹp

**Always at the end** chạy cả khi một bước phía trên bị từ chối hoặc lỗi. Một lời gọi dọn dẹp cần giá trị mà function chưa kịp tạo (chưa có đơn nào để huỷ) thì được ghi là *was not needed*.

- **Trong bài test**, phần dọn dẹp chạy sau khi đã đọc các giá trị của case, nên số tiền trước và sau cho thấy đúng việc case đã làm. Dọn xong, Corestra chờ thêm bằng thời gian chờ của một case rồi đọc lại giá trị, để việc dọn dẹp không bị tính cho case sau. Case đầu tiên được chấp nhận và có dọn dẹp được theo dõi tới 8 giây, để biết phần dọn dẹp tự làm đổi những gì. Nếu sau đó một giá trị đổi khác đi trong lúc dọn, case đó là **No verdict**: chạy lại riêng case đó để biết chắc. Chỉ phần dọn dẹp của function mà bài test gọi trực tiếp mới chờ được như vậy; function nằm bên trong dọn ngay khi nó xong, và kết quả sẽ nhắc nếu việc đó ảnh hưởng tới giá trị.
- **Trong vòng lặp**, mỗi vật được tạo ra được dọn riêng, vật tạo sau dọn trước. Với vòng lặp lồng nhau, thứ tự các bước dọn quyết định vật con hay vật cha đi trước.
- Số request dọn dẹp nằm trong **Limits** và được để dành từ đầu. Nếu không đủ chỗ, Corestra nói trước khi chạy.
- **Gives back** được tính trước khi dọn, nên không dùng được kết quả của bước dọn dẹp.

Sau khi bạn bấm **Stop**, Corestra **không** tự gửi gì thêm. Phần dọn dẹp còn lại, hoặc đã chạy mà không được, hiện thành một dòng trong bài test và trong **Try once** (kể cả ở view **Functions** sau khi đóng cửa sổ sửa), kèm nút **▶ Run clean-up now**. Nó chạy đúng các bước, giá trị và người của lần đó, kể cả khi function đã được sửa.

## Đọc kết quả

**Try once**, **Results** của bài test và 503 của Repeater cùng ghi lại đường đã đi:

```
› order: accepted (200)
› If order.status (PENDING) = PENDING: yes
› ok as Dana: accepted (200)
› Clean-up: undo: accepted (200)
```

Danh sách request bên dưới có mọi request bên trong, kèm người gửi. Trong **Plan** của bài test, các bước bên trong hiện thụt vào dưới lời gọi, chỉ để xem; sửa ở view **Functions**.

Trước khi chạy, bài test cộng cả các vòng lặp vào số request ước lượng và nói tổng thời gian chờ.

## If/Then trong flow mà function gọi

Rule **If/Then** của một flow chạy trong bài test hoặc function cũng theo luật ba kết quả: thiếu giá trị để so thì flow dừng và nêu rule nào. Nếu giá trị có thể vắng mặt, thêm điều kiện *Exists* vào rule. Chạy trực tiếp trong Flowise, khi đăng nhập và với Auto Trigger thì vẫn như trước: điều kiện coi như không đúng (điều kiện phủ định coi như đúng). View **Log** có cảnh báo khi rule vì vậy mà được áp dụng.

## Giới hạn

- Function gọi nhau tối đa 5 tầng, không được tự gọi lại chính nó; vòng lặp lồng nhau tối đa 5 tầng.
- Không dùng được trong **At the same time** và **Change the flow** của scenario: hai khối đó cần một flow. Hãy gọi thẳng function của flow ở đó.
- Khi gọi từ Repeater và Intruder, function dừng theo **Limits** của nó; Corestra chờ thêm nhiều nhất 60 giây cho request cuối và phần dọn dẹp.
- Xoá hoặc đổi tên một function đang được dùng bên trong: Corestra nêu tên những function dùng nó. Function thiếu một mảnh thì không chạy và nói thiếu gì.
- Không có JavaScript hay shell.
