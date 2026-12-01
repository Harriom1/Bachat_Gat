'use strict';

const foreclosureTranslations = Object.fromEntries(`
Statement language|विवरणाची भाषा|विवरण की भाषा
Foreclosure method|मुदतपूर्व परतफेडीची पद्धत|समयपूर्व भुगतान की विधि
Standard Bank Foreclosure|बँकेच्या पद्धतीने मुदतपूर्व परतफेड|बैंक पद्धति से समयपूर्व भुगतान
Daily interest using Actual/365.|प्रत्यक्ष दिवसांनुसार Actual/365 पद्धतीने व्याज.|वास्तविक दिनों के आधार पर Actual/365 से ब्याज।
Custom Month-wise Foreclosure|विशेष मासिक पद्धतीने मुदतपूर्व परतफेड|विशेष मासिक विधि से समयपूर्व भुगतान
A full additional month of interest applies after the 10th, subject to advance interest already settled.|आगाऊ भरलेले व्याज लक्षात घेऊन १० तारखेनंतर एका पूर्ण महिन्याचे व्याज लागते.|अग्रिम चुकाए गए ब्याज को ध्यान में रखते हुए १० तारीख के बाद पूरे एक महीने का ब्याज लगता है।
Payment value date|रक्कम जमा झाल्याची तारीख|भुगतान की प्रभावी तिथि
Waiver reason, if applicable|लागू असल्यास शुल्कमाफीचे कारण|लागू होने पर शुल्क माफी का कारण
Preview calculation|हिशेब पाहा|गणना देखें
Configure foreclosure charge|मुदतपूर्व परतफेड शुल्क ठरवा|समयपूर्व भुगतान शुल्क तय करें
Charge type|शुल्काचा प्रकार|शुल्क का प्रकार
No charge|शुल्क नाही|कोई शुल्क नहीं
Fixed amount|निश्चित रक्कम|निश्चित राशि
Percentage of principal|मूळ रकमेची टक्केवारी|मूलधन का प्रतिशत
Charge value|शुल्काचे मूल्य|शुल्क का मान
Loan agreement clause|कर्ज करारातील कलम|ऋण समझौते की धारा
Applicable permission basis|लागू परवानगीचा आधार|लागू अनुमति का आधार
Save charge policy|शुल्क धोरण जतन करा|शुल्क नीति सहेजें
Review and confirm|तपासा आणि पुष्टी करा|जाँचें और पुष्टि करें
Record verified payment|पडताळलेला भरणा नोंदवा|सत्यापित भुगतान दर्ज करें
Amount received (₹)|जमा रक्कम (₹)|प्राप्त राशि (₹)
Receipt reference|पावती संदर्भ|रसीद संदर्भ
Payment method|भरणा पद्धत|भुगतान का तरीका
Cash|रोख|नकद
Bank transfer|बँक हस्तांतरण|बैंक हस्तांतरण
Cheque|धनादेश|चेक
Receipt value date|पावतीची प्रभावी तारीख|रसीद की प्रभावी तिथि
I verified that the payment cleared and the receipt matches the approved value date.|भरणा जमा झाला असून पावतीची तारीख मंजूर तारखेशी जुळते याची मी खात्री केली आहे.|मैंने सत्यापित किया है कि भुगतान जमा हो गया है और रसीद की तिथि अनुमोदित तिथि से मिलती है।
For a payment on a different date, preview and confirm a new payoff first.|वेगळ्या तारखेच्या भरण्यासाठी आधी त्या तारखेचा नवीन हिशेब पाहून पुष्टी करा.|अलग तिथि पर भुगतान के लिए पहले उस तिथि की नई गणना देखें और पुष्टि करें।
Post verified payment|पडताळलेला भरणा नोंदवा|सत्यापित भुगतान दर्ज करें
Approve adjustment credit|समायोजन सवलत मंजूर करा|समायोजन क्रेडिट स्वीकृत करें
Credit reference|सवलतीचा संदर्भ|क्रेडिट संदर्भ
Credit amount (₹)|सवलतीची रक्कम (₹)|क्रेडिट राशि (₹)
Credit value date|सवलत लागू होण्याची तारीख|क्रेडिट की प्रभावी तिथि
Reason|कारण|कारण
Approve credit|सवलत मंजूर करा|क्रेडिट स्वीकृत करें
Reverse latest receipt|शेवटची पावती रद्द करा|सबसे हाल की रसीद उलटें
Original receipt reference|मूळ पावतीचा संदर्भ|मूल रसीद का संदर्भ
Reversal reference|रद्द नोंदीचा संदर्भ|उलट प्रविष्टि का संदर्भ
I verified that this receipt must be reversed.|ही पावती रद्द करणे आवश्यक असल्याची मी खात्री केली आहे.|मैंने सत्यापित किया है कि इस रसीद को उलटना आवश्यक है।
Post audited reversal|लेखापरीक्षणासाठी रद्द नोंद करा|लेखापरीक्षा सहित उलट प्रविष्टि दर्ज करें
Confirm foreclosure calculation|मुदतपूर्व परतफेडीच्या हिशेबाची पुष्टी करा|समयपूर्व भुगतान की गणना की पुष्टि करें
Back|मागे|वापस
Confirm calculation|हिशेबाची पुष्टी करा|गणना की पुष्टि करें
Administrator|प्रशासक|प्रशासक
Super Administrator|मुख्य प्रशासक|मुख्य प्रशासक
President|अध्यक्ष|अध्यक्ष
Secretary|सचिव|सचिव
Confirmed|पुष्टी झाली|पुष्टि हुई
Partially paid|अंशतः भरले|आंशिक भुगतान
Closed|बंद|बंद
Foreclosure receipt|मुदतपूर्व परतफेडीची पावती|समयपूर्व भुगतान की रसीद
Confirmed foreclosure statement|मुदतपूर्व परतफेडीचे पुष्टी केलेले विवरण|समयपूर्व भुगतान का पुष्ट विवरण
Foreclosure reference|मुदतपूर्व परतफेडीचा संदर्भ|समयपूर्व भुगतान संदर्भ
Status|स्थिती|स्थिति
Confirmed by|पुष्टी करणारे|पुष्टि करने वाले
Confirmed at|पुष्टीची वेळ|पुष्टि का समय
Received|जमा रक्कम|प्राप्त राशि
Remaining|उर्वरित रक्कम|शेष राशि
Closed at|बंद केल्याची वेळ|बंद होने का समय
Loan information|कर्जाची माहिती|ऋण की जानकारी
Loan ID|कर्ज क्रमांक|ऋण क्रमांक
Member|सदस्य|सदस्य
Group|गट|समूह
Original principal|मूळ कर्जरक्कम|मूल ऋण राशि
Disbursement|कर्ज वितरण|ऋण वितरण
Start date|सुरुवातीची तारीख|प्रारंभ तिथि
Tenure|कालावधी|अवधि
months|महिने|महीने
EMI|मासिक हप्ता|मासिक किस्त
Value date|प्रभावी तारीख|प्रभावी तिथि
Method|पद्धत|विधि
Payment history|भरण्याचा इतिहास|भुगतान का इतिहास
Scheduled EMIs|नियोजित हप्ते|निर्धारित किस्तें
Settled EMIs|निकाली निघालेले हप्ते|चुकाई गई किस्तें
Unpaid installments due|देय असलेले थकीत हप्ते|देय बकाया किस्तें
Last recorded installment payment|शेवटचा नोंदवलेला हप्ता|अंतिम दर्ज किस्त भुगतान
Principal repaid|भरलेली मूळ रक्कम|चुकाया गया मूलधन
Interest paid|भरलेले व्याज|चुकाया गया ब्याज
Extra principal payments|मूळ रकमेची अतिरिक्त परतफेड|मूलधन का अतिरिक्त भुगतान
Advance EMIs applied to the loan|कर्जाला लागू केलेले आगाऊ हप्ते|ऋण में समायोजित अग्रिम किस्तें
Outstanding principal|थकीत मूळ रक्कम|बकाया मूलधन
Monthly rate|मासिक व्याजदर|मासिक ब्याज दर
Nominal annual rate|नाममात्र वार्षिक व्याजदर|नाममात्र वार्षिक ब्याज दर
Rate conversion|व्याजदर रूपांतरण|ब्याज दर रूपांतरण
Monthly rate × 12|मासिक दर × १२|मासिक दर × १२
Annual rate ÷ 12 for monthly calculations|मासिक हिशेबासाठी वार्षिक दर ÷ १२|मासिक गणना के लिए वार्षिक दर ÷ १२
Interest covered through|या तारखेपर्यंतचे व्याज हिशेबात घेतले|इस तिथि तक का ब्याज शामिल है
Day-count convention|दिवस मोजण्याची पद्धत|दिन गिनने की पद्धति
Elapsed days|झालेले दिवस|बीते दिन
Formula|सूत्र|सूत्र
Sum of principal × days × annual rate ÷ 365|एकूण (मूळ रक्कम × दिवस × वार्षिक दर ÷ ३६५)|योग (मूलधन × दिन × वार्षिक दर ÷ ३६५)
Sum of principal × days × monthly rate × 12 ÷ 365|मुद्दल × दिवस × मासिक दर × १२ ÷ ३६५ यांची बेरीज|मूलधन × दिन × मासिक दर × १२ ÷ ३६५ का योग
Monthly cutoff|मासिक अंतिम तारीख|मासिक कटऑफ
Day|तारीख|तारीख
Value date relative to cutoff|अंतिम तारखेच्या तुलनेत प्रभावी तारीख|कटऑफ के सापेक्ष प्रभावी तिथि
After cutoff|अंतिम तारखेनंतर|कटऑफ के बाद
On or before cutoff|अंतिम तारखेला किंवा त्याआधी|कटऑफ पर या उससे पहले
Full additional month applied|पूर्ण महिन्याचे अतिरिक्त व्याज लागू|पूरे महीने का अतिरिक्त ब्याज लागू
Yes|होय|हाँ
No|नाही|नहीं
Outstanding principal × monthly rate|थकीत मूळ रक्कम × मासिक दर|बकाया मूलधन × मासिक दर
Outstanding principal × monthly rate × months|थकीत मूळ रक्कम × मासिक दर × महिने|बकाया मूलधन × मासिक दर × महीने
Additional monthly cutoffs crossed|ओलांडलेल्या अतिरिक्त मासिक अंतिम तारखा|पार हुई अतिरिक्त मासिक कटऑफ तिथियाँ
Interest accrued since the previous receipt|मागील पावतीनंतर जमा झालेले व्याज|पिछली रसीद के बाद जुड़ा ब्याज
Additional interest|अतिरिक्त व्याज|अतिरिक्त ब्याज
From (exclusive)|पासून (सुरुवातीचा दिवस वगळून)|से (प्रारंभ का दिन छोड़कर)
Through (inclusive)|पर्यंत (शेवटचा दिवस धरून)|तक (अंतिम दिन सहित)
Days|दिवस|दिन
Principal|मूळ रक्कम|मूलधन
Interest calculation|व्याजाचा हिशेब|ब्याज की गणना
Unpaid installments|थकीत हप्ते|बकाया किस्तें
Scheduled principal is included in the payoff principal. Only unpaid interest and overdue charges add to the payoff.|नियोजित मूळ रक्कम परतफेडीच्या मूळ रकमेत समाविष्ट आहे. फक्त थकीत व्याज आणि विलंब शुल्क वेगळे जोडले जाते.|निर्धारित मूलधन भुगतान के मूलधन में शामिल है। केवल बकाया ब्याज और विलंब शुल्क अलग से जोड़े जाते हैं।
Installment details are from the initial payoff. The current balance reflects subsequent receipts and credits.|हप्त्यांचे तपशील पहिल्या हिशेबातील आहेत. सध्याच्या रकमेत नंतरचे भरणे व सवलती धरल्या आहेत.|किस्तों का विवरण प्रारंभिक गणना से है। वर्तमान शेष में बाद के भुगतान और क्रेडिट शामिल हैं।
Due date|देय तारीख|देय तिथि
Interest|व्याज|ब्याज
Opening principal|सुरुवातीची मूळ रक्कम|प्रारंभिक मूलधन
Paid|भरले|चुकाया
Unpaid principal|थकीत मूळ रक्कम|बकाया मूलधन
Unpaid interest|थकीत व्याज|बकाया ब्याज
Remaining incl. charges|शुल्कासह उर्वरित रक्कम|शुल्क सहित शेष राशि
Overdue days|विलंबाचे दिवस|विलंब के दिन
Overdue charge|विलंब शुल्क|विलंब शुल्क
All installments due by the value date are settled.|प्रभावी तारखेपर्यंतचे सर्व देय हप्ते निकाली निघाले आहेत.|प्रभावी तिथि तक देय सभी किस्तें चुकाई गई हैं।
Charges and credits|शुल्क आणि सवलती|शुल्क और क्रेडिट
Configured value|ठरवलेले मूल्य|निर्धारित मान
Calculation base|हिशेबाचा आधार|गणना का आधार
Calculated charge|हिशेबानुसार शुल्क|गणना किया गया शुल्क
Charge waived|माफ केलेले शुल्क|माफ किया गया शुल्क
Waiver reason|शुल्कमाफीचे कारण|शुल्क माफी का कारण
Waiver approved by|शुल्कमाफी मंजूर करणारे|शुल्क माफी स्वीकृत करने वाले
Agreement clause|करारातील कलम|समझौते की धारा
Permission basis|परवानगीचा आधार|अनुमति का आधार
Advance interest credit|आगाऊ व्याजाची सवलत|अग्रिम ब्याज क्रेडिट
Adjustment credits|समायोजन सवलती|समायोजन क्रेडिट
Payoff calculation|मुदतपूर्व परतफेडीचा हिशेब|समयपूर्व भुगतान की गणना
+ Unpaid contractual interest|+ करारानुसार थकीत व्याज|+ समझौते के अनुसार बकाया ब्याज
+ Additional interest|+ अतिरिक्त व्याज|+ अतिरिक्त ब्याज
+ Overdue charges|+ विलंब शुल्क|+ विलंब शुल्क
+ Foreclosure charge|+ मुदतपूर्व परतफेड शुल्क|+ समयपूर्व भुगतान शुल्क
+ Other permitted fees|+ इतर अनुमत शुल्क|+ अन्य अनुमत शुल्क
− Advance interest credit|− आगाऊ व्याजाची सवलत|− अग्रिम ब्याज क्रेडिट
− Adjustment credits|− समायोजन सवलती|− समायोजन क्रेडिट
Total payable|एकूण देय रक्कम|कुल देय राशि
Posted payments|नोंदवलेले भरणे|दर्ज भुगतान
Reference|संदर्भ|संदर्भ
Overdue charges|विलंब शुल्क|विलंब शुल्क
Foreclosure charge|मुदतपूर्व परतफेड शुल्क|समयपूर्व भुगतान शुल्क
Transaction IDs|व्यवहार क्रमांक|लेनदेन क्रमांक
Approved by|मंजूर करणारे|स्वीकृत करने वाले
Amount|रक्कम|राशि
Reversed|रद्द केले|उलटा गया
Posted|नोंदवले|दर्ज
Receipt reversals|पावती रद्द नोंदी|रसीद उलट प्रविष्टियाँ
Reopened after reversal|पावती रद्द केल्यानंतर पुन्हा सुरू|रसीद उलटने के बाद फिर खोला गया
Open foreclosure from a loan account.|कर्ज खात्यातून ही प्रक्रिया उघडा.|ऋण खाते से यह प्रक्रिया खोलें।
Only servicing loans can be foreclosed.|चालू कर्जाचीच मुदतपूर्व परतफेड करता येते.|केवल चालू ऋण का समयपूर्व भुगतान किया जा सकता है।
`.trim().split('\n').map(line => {
  const [en, mr, hi] = line.split('|');
  return [en, { mr, hi }];
}));

function foreclosureText(label, language) {
  return foreclosureTranslations[label]?.[language] || label;
}

if (typeof module !== 'undefined') module.exports = { foreclosureText };
