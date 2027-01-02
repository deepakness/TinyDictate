package expo.modules.tinyasr.engine

/** Words whose usual spelling in Latin letters does not follow from how they sound. */
internal object HinglishWords {
  /** [key] as [Hinglish.normalize] returns it. */
  fun find(key: String): String? {
    HINDI[key]?.let { return it }
    ENGLISH[key]?.let { return it }
    // Plurals of English words: कार्ड्स, फोटोज.
    val single = when {
      key.endsWith("्स") -> key.dropLast(2)
      key.endsWith("ज") && key.length > 3 -> key.dropLast(1)
      else -> return null
    }
    return ENGLISH[single]?.takeIf { it.last().isLetter() && it.last() !in "sxz" }?.let { it + "s" }
  }

  /** One word a line: the Latin spelling, then how it can be written in Devanagari. */
  private fun parse(table: String): Map<String, String> {
    val out = HashMap<String, String>()
    for (line in table.lineSequence()) {
      val parts = line.trim().split(' ')
      for (i in 1 until parts.size) out[Hinglish.normalize(parts[i])] = parts[0].replace('_', ' ')
    }
    return out
  }

  private val HINDI by lazy {
    parse(
      """
main मैं
mein में
hoon हूँ
hai है
hain हैं
ho हो
tha था
the थे
thi थी
thin थीं
nahi नहीं नही
haan हाँ
na ना
ji जी
aap आप
aapka आपका
aapki आपकी
aapke आपके
aapko आपको
aapse आपसे
aapne आपने
hum हम
humein हमें
humara हमारा
humari हमारी
humare हमारे
humne हमने
humko हमको
humse हमसे
maine मैंने
unhone उन्होंने
inhone इन्होंने
jinhone जिन्होंने
tumhe तुम्हें
unhe उन्हें
inhe इन्हें
jinhe जिन्हें
yeh यह
ye ये
woh वह
wo वो
kya क्या
kyun क्यों क्यूँ
kyunki क्योंकि
kaun कौन
kaise कैसे
kahan कहाँ
yahan यहाँ
wahan वहाँ
jahan जहाँ
kab कब
toh तो
bhi भी
phir फिर
par पर
aur और
lekin लेकिन
isliye इसलिए इसलिये
warna वरना
shayad शायद
zaroor ज़रूर
zaroorat ज़रूरत
zaroori ज़रूरी
zyada ज़्यादा
thoda थोड़ा
thodi थोड़ी
thode थोड़े
bahut बहुत
accha अच्छा
acchi अच्छी
acche अच्छे
theek ठीक
sahi सही
bas बस
kuch कुछ
sab सब
saath साथ
baad बाद
pehle पहले
pehla पहला
pehli पहली
andar अंदर
bahar बाहर
aage आगे
peeche पीछे
neeche नीचे
upar ऊपर
paas पास
door दूर
idhar इधर
udhar उधर
aaj आज
kal कल
parso परसों
abhi अभी
subah सुबह
shaam शाम
raat रात
din दिन
saal साल
hafta हफ़्ता
mahina महीना
mahine महीने
waqt वक़्त
samay समय
baat बात
baatein बातें
kaam काम
naam नाम
ghar घर
log लोग
logon लोगों
bhai भाई
behen बहन
maa माँ
papa पापा
mummy मम्मी
beta बेटा
beti बेटी
dost दोस्त
yaar यार
aadmi आदमी
aurat औरत
baccha बच्चा
bacche बच्चे
pyaar प्यार
shaadi शादी
zindagi ज़िंदगी
khushi ख़ुशी
khush ख़ुश
dukaan दुकान
khaana खाना
paani पानी
chai चाय
doodh दूध
gaadi गाड़ी
raasta रास्ता
gaon गाँव
sheher शहर
paisa पैसा
paise पैसे
rupaye रुपये रुपए
rupay रुपय
hazaar हज़ार
lakh लाख
crore करोड़
teen तीन
chaar चार
paanch पाँच
chhe छह छः
saat सात
aath आठ
nau नौ
das दस
bees बीस
pachaas पचास
sau सौ
aana आना
aaya आया
aayi आई आयी
aaye आए आये
aao आओ
aata आता
aati आती
aate आते
aa आ
aaiye आइए आइये
aaunga आऊँगा
aaungi आऊँगी
aayega आएगा आयेगा
aayegi आएगी आयेगी
aayenge आएँगे आयेंगे
jaana जाना
jaata जाता
jaati जाती
jaate जाते
jaa जा
jao जाओ
jaiye जाइए जाइये
jaunga जाऊँगा
jaungi जाऊँगी
jayega जाएगा जायेगा
jayegi जाएगी जायेगी
jayenge जाएँगे जायेंगे
gaya गया
gayi गई गयी
gaye गए गये
nayi नई नयी
naye नए नये
liye लिए लिये
kiye किए किये
diye दिए दिये
chahiye चाहिए चाहिये
kijiye कीजिए कीजिये
dijiye दीजिए दीजिये
hoga होगा
hogi होगी
honge होंगे
hua हुआ
hui हुई
hue हुए
raha रहा
rahi रही
rahe रहे
rehna रहना
rehta रहता
rehti रहती
rehte रहते
kehna कहना
kehta कहता
kehti कहती
kehte कहते
keh कह
wala वाला
wali वाली
wale वाले
wapas वापस
wajah वजह
sawaal सवाल
jawaab जवाब
matlab मतलब
maloom मालूम
maaf माफ़
maafi माफ़ी
mushkil मुश्किल
aasaan आसान
namaste नमस्ते
dhanyavaad धन्यवाद
shukriya शुक्रिया
kripya कृपया
swagat स्वागत
haath हाथ
aankh आँख
aankhein आँखें
saaf साफ़
jaldi जल्दी
dheere धीरे
jhooth झूठ
sach सच
cheez चीज़
cheezein चीज़ें
umeed उम्मीद
zinda ज़िंदा
koshish कोशिश
puch पूछ
pucho पूछो
puchna पूछना
taiyaar तैयार
kharaab ख़राब
khatam ख़त्म
band बंद
khola खोला
dekho देखो
dekhna देखना
dikhao दिखाओ
batao बताओ
bataiye बताइए बताइये
karein करें
karenge करेंगे
karunga करूँगा
karungi करूँगी
le ले
lo लो
kaafi काफ़ी
bilkul बिल्कुल बिलकुल
waise वैसे
jaise जैसे
aise ऐसे
aisa ऐसा
aisi ऐसी
jaisa जैसा
kaisa कैसा
kaisi कैसी
hi ही
humesha हमेशा
kabhi कभी
bhaiya भैया
didi दीदी
sir सर
saab साहब
hindi हिंदी
bharat भारत
dilli दिल्ली
mumbai मुंबई
"""
    )
  }

  private val ENGLISH by lazy {
    parse(
      """
TV टीवी
IT आईटी
ID आईडी
AC एसी
PM पीएम
PC पीसी
PR पीआर
OK ओके
AI एआई
CM सीएम
DJ डीजे
EV ईवी
GB जीबी
HR एचआर
MP एमपी
PG पीजी
UP यूपी
OTP ओटीपी
EMI ईएमआई
UPI यूपीआई
access एक्सेस
account अकाउंट एकाउंट
add ऐड एड
address एड्रेस ऐड्रेस
admission एडमिशन
advance एडवांस
agreement एग्रीमेंट
airport एयरपोर्ट
album एल्बम
amount अमाउंट एमाउंट
API एपीआई
app ऐप एप
application एप्लीकेशन एप्लिकेशन
apply अप्लाई
appointment अपॉइंटमेंट अपॉइन्टमेंट
approve अप्रूव
area एरिया
article आर्टिकल
assignment असाइनमेंट
attach अटैच
attend अटेंड
audio ऑडियो
auto ऑटो
available अवेलेबल
average एवरेज
baby बेबी
back बैक
backup बैकअप
bag बैग
balance बैलेंस
bank बैंक
battery बैटरी
best बेस्ट
bike बाइक
bill बिल
birthday बर्थडे
block ब्लॉक
boat बोट
book बुक
booking बुकिंग
boss बॉस
bottle बोतल
box बॉक्स
boy बॉय
brand ब्रांड
break ब्रेक
browser ब्राउज़र
budget बजट
bug बग
building बिल्डिंग
business बिज़नेस बिजनेस
busy बिज़ी
button बटन
bye बाय
cab कैब
call कॉल
camera कैमरा
cancel कैंसिल कैंसल
car कार
card कार्ड
care केयर
career करियर कैरियर
cash कैश
center सेंटर
chance चांस
change चेंज
channel चैनल
charge चार्ज
charger चार्जर
chat चैट
ChatGPT चैटजीपीटी
check चेक चैक
child चाइल्ड
class क्लास
Claude क्लॉड
clean क्लीन
clear क्लियर
click क्लिक
client क्लाइंट
close क्लोज़
code कोड
coffee कॉफ़ी
college कॉलेज
color कलर
comment कमेंट
company कंपनी
complaint कंप्लेंट
complete कंप्लीट
computer कंप्यूटर
confirm कंफर्म कन्फर्म
confuse कंफ्यूज कन्फ्यूज
connect कनेक्ट
connection कनेक्शन
contact कॉन्टैक्ट कांटेक्ट
content कंटेंट
control कंट्रोल
copy कॉपी
correct करेक्ट
cost कॉस्ट
country कंट्री
course कोर्स
cover कवर
credit क्रेडिट
customer कस्टमर
daily डेली
data डेटा डाटा
date डेट
deadline डेडलाइन
deal डील
decide डिसाइड
delete डिलीट
deliver डिलीवर
delivery डिलीवरी डिलिवरी
department डिपार्टमेंट
deploy डिप्लॉय
deposit डिपॉजिट
design डिज़ाइन
detail डिटेल
developer डेवलपर
device डिवाइस
dictate डिक्टेट
different डिफरेंट
digital डिजिटल
dinner डिनर
direct डायरेक्ट
discount डिस्काउंट
discuss डिस्कस
discussion डिस्कशन
doctor डॉक्टर
document डॉक्यूमेंट डॉक्युमेंट
double डबल
download डाउनलोड
draft ड्राफ्ट
dress ड्रेस
drive ड्राइव
driver ड्राइवर
easy ईज़ी
edit एडिट
education एजुकेशन
email ईमेल
emergency इमरजेंसी
employee एम्प्लॉई
energy एनर्जी
engine इंजन
engineer इंजीनियर
English इंग्लिश
enjoy एंजॉय
enter एंटर
entry एंट्री
error एरर
evening ईवनिंग
event इवेंट
exam एग्ज़ाम एग्जाम
example एग्जांपल
excel एक्सेल
experience एक्सपीरियंस
expert एक्सपर्ट
extra एक्स्ट्रा
Facebook फेसबुक
fail फ़ेल
family फ़ैमिली
fan फैन
fast फास्ट
fee फ़ी
feedback फीडबैक
feel फील
fees फीस
file फ़ाइल
film फ़िल्म
final फ़ाइनल
fire फायर
first फर्स्ट
fit फिट
fix फिक्स
flat फ्लैट
flight फ्लाइट
folder फोल्डर
follow फॉलो
food फूड
football फुटबॉल
form फॉर्म
forward फॉरवर्ड
free फ्री
Friday फ्राइडे
fridge फ्रिज
friend फ्रेंड
full फुल
future फ्यूचर
game गेम
garden गार्डन
gas गैस
gate गेट
Gemini जेमिनी
gift गिफ्ट
girlfriend गर्लफ्रेंड
GitHub गिटहब
glass ग्लास
goal गोल
good गुड
Google गूगल
government गवर्नमेंट
green ग्रीन
group ग्रुप
guide गाइड
gym जिम
half हाफ
happy हैप्पी
hardware हार्डवेयर
health हेल्थ
hello हेलो हैलो
help हेल्प
highlight हाईलाइट
holiday हॉलिडे
homework होमवर्क
hospital हॉस्पिटल
hotel होटल
hour आवर
icon आइकन
idea आइडिया
image इमेज
important इम्पॉर्टेंट इंपोर्टेंट इंपॉर्टेंट
information इंफॉर्मेशन इनफॉर्मेशन
install इंस्टॉल
Instagram इंस्टाग्राम
insurance इंश्योरेंस
interest इंटरेस्ट
internet इंटरनेट
interview इंटरव्यू
invest इन्वेस्ट
invite इनवाइट इन्वाइट
invoice इनवॉइस इन्वॉइस
iPhone आईफोन
issue इश्यू
item आइटम
job जॉब
join जॉइन ज्वाइन
June जून
keyboard कीबोर्ड
kitchen किचन
language लैंग्वेज
laptop लैपटॉप
late लेट
latest लेटेस्ट
launch लॉन्च
lecture लेक्चर
level लेवल
library लाइब्रेरी
license लाइसेंस
life लाइफ
lift लिफ्ट
light लाइट
like लाइक
line लाइन
link लिंक
list लिस्ट
live लाइव
load लोड
loan लोन
local लोकल
location लोकेशन
login लॉगिन लॉगइन
logout लॉगआउट
lunch लंच
machine मशीन
madam मैडम
mail मेल
management मैनेजमेंट
manager मैनेजर
map मैप
March मार्च
market मार्केट
marketing मार्केटिंग
match मैच
material मटेरियल मटीरियल
maximum मैक्सिमम
medical मेडिकल
medicine मेडिसिन
meeting मीटिंग
member मेंबर
menu मेन्यू मेनू
message मैसेज मेसेज
metro मेट्रो
mic माइक
middle मिडिल
minute मिनट
miss मिस
mobile मोबाइल
mode मोड
model मॉडल
Monday मंडे
month मंथ
morning मॉर्निंग
move मूव
movie मूवी
music म्यूजिक
network नेटवर्क
new न्यू
news न्यूज़
next नेक्स्ट
night नाइट
note नोट
notification नोटिफिकेशन
number नंबर
off ऑफ
offer ऑफर
office ऑफिस
official ऑफिशियल
offline ऑफलाइन
online ऑनलाइन
open ओपन
operation ऑपरेशन
option ऑप्शन
order ऑर्डर आर्डर
original ओरिजिनल
page पेज
paper पेपर
parcel पार्सल
park पार्क
parking पार्किंग
part पार्ट
party पार्टी
password पासवर्ड
paste पेस्ट
payment पेमेंट
Paytm पेटीएम
pen पेन
percent परसेंट
perfect परफेक्ट
permission परमिशन
person पर्सन
personal पर्सनल
petrol पेट्रोल
phone फ़ोन
photo फ़ोटो
pin पिन
plan प्लान
plate प्लेट
platform प्लेटफॉर्म प्लेटफार्म
play प्ले
player प्लेयर
please प्लीज़
point पॉइंट
police पुलिस
policy पॉलिसी
possible पॉसिबल
post पोस्ट
power पावर
practice प्रैक्टिस
premium प्रीमियम
prepare प्रिपेयर
presentation प्रेजेंटेशन
president प्रेसिडेंट
price प्राइस
print प्रिंट
printer प्रिंटर
private प्राइवेट
problem प्रॉब्लम प्रोब्लम
process प्रोसेस
product प्रोडक्ट
professional प्रोफेशनल
professor प्रोफेसर
profile प्रोफाइल
profit प्रॉफिट
program प्रोग्राम
project प्रोजेक्ट
public पब्लिक
push पुश
quality क्वालिटी
question क्वेश्चन
quick क्विक
rate रेट
rating रेटिंग
ready रेडी
receive रिसीव
recharge रिचार्ज
record रिकॉर्ड
recording रिकॉर्डिंग
red रेड
reel रील
refund रिफंड
register रजिस्टर
reject रिजेक्ट
remove रिमूव
rent रेंट
repeat रिपीट
reply रिप्लाई
report रिपोर्ट
request रिक्वेस्ट
restaurant रेस्टोरेंट
result रिज़ल्ट
return रिटर्न
review रिव्यू
ride राइड
road रोड
room रूम
route रूट
safe सेफ
salary सैलरी
sale सेल
Saturday सैटरडे
save सेव
scan स्कैन
schedule शेड्यूल
school स्कूल
science साइंस
score स्कोर
screen स्क्रीन
screenshot स्क्रीनशॉट
search सर्च
seat सीट
second सेकंड सेकेंड
send सेंड
serious सीरियस
server सर्वर
service सर्विस
set सेट
setting सेटिंग
share शेयर
shift शिफ्ट
shirt शर्ट
shop शॉप
shopping शॉपिंग
show शो
sign साइन
signal सिग्नल
simple सिंपल
single सिंगल
site साइट
size साइज़
slow स्लो
smart स्मार्ट
software सॉफ्टवेयर
solution सॉल्यूशन
song सॉन्ग
sorry सॉरी
sound साउंड
speaker स्पीकर
special स्पेशल
speed स्पीड
staff स्टाफ
stage स्टेज
start स्टार्ट
state स्टेट
station स्टेशन
status स्टेटस
step स्टेप
stop स्टॉप
store स्टोर
story स्टोरी
straight स्ट्रेट
strong स्ट्रॉन्ग
student स्टूडेंट
studio स्टूडियो
study स्टडी
style स्टाइल
subject सब्जेक्ट
submit सबमिट
subscribe सब्सक्राइब
success सक्सेस
Sunday संडे
super सुपर
support सपोर्ट
sure श्योर
switch स्विच
system सिस्टम
table टेबल
target टारगेट
task टास्क
tax टैक्स
taxi टैक्सी
teacher टीचर
team टीम
tech टेक
technology टेक्नोलॉजी
Telegram टेलीग्राम
temperature टेंपरेचर
tension टेंशन
test टेस्ट
text टेक्स्ट
thank थैंक
thanks थैंक्स
ticket टिकट
time टाइम
title टाइटल
today टुडे
tomorrow टुमॉरो
top टॉप
total टोटल
track ट्रैक
traffic ट्रैफिक
train ट्रेन
training ट्रेनिंग
transfer ट्रांसफर
travel ट्रैवल
trip ट्रिप
try ट्राई
TinyDictate टाइनीडिक्टेट
type टाइप
typing टाइपिंग
update अपडेट
upgrade अपग्रेड
upload अपलोड
urgent अर्जेंट
use यूज़
user यूज़र
vacation वेकेशन
value वैल्यू
verify वेरिफाई
version वर्जन
video वीडियो विडियो
view व्यू
visit विजिट
voice वॉइस वॉयस
wait वेट
wallet वॉलेट
warning वॉर्निंग
watch वॉच
water वाटर वॉटर
website वेबसाइट
week वीक
weekend वीकेंड
WhatsApp व्हाट्सएप व्हाट्सऐप वॉट्सऐप व्हाट्सप
WiFi वाईफाई
window विंडो
winner विनर
word वर्ड
work वर्क
world वर्ल्ड
year ईयर
yes यस
YouTube यूट्यूब
zero जीरो
zoom ज़ूम
"""
    )
  }
}
