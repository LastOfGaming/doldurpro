Alan Doldurucu (Fabric 1.21.6)

Kurulum
 /doldur kose      : zemin bloğuna bakarak 1. köşe
 /doldur karsi     : karşı köşe
 /doldur kaynak    : bir sandığa/fıçıya/shulker'a bakarak ekle (birden fazla eklenebilir)
 /doldur kaynak temizle
 /doldur yukseklik N  : kat sayısı
 /doldur hiz 1-5      : hız (1 yavaş ve insan gibi, 5 en hızlı)
 /doldur basla | durdur | iptal | durum
   durdur: ilerleme kalır. iptal: köşeler, kaynaklar, blok türü ve ilerleme tamamen silinir.      (U tuşu başlatır/durdurur)

Çalışma
 Blok türü ilk açılan kaynaktaki ilk bloktur (shulker kutuları hariç). Sonra yalnızca o tür alınır.
 Alan yılan düzeninde, koyduğu bloğun üstünde yürüyerek doldurulur. Tek kat bitince yeni kat son hücrenin üstünden başlar.
 Blok almaya giderken uçar (/is fly gerekir), geri dönünce yere iner.
 Her ziyarette envanterin boş yerlerini bloklarla doldurur; kaynak boşalırsa sıradaki kaynağa geçer, sonra çalışma alanına uçup geri döner.
 Shulker kaynaklar yerleştirilmiş olmalı; üstü ya da yanı boş olan bir yüzü açılır.

Yürüme: düz çizgideki iki hücre hazırsa 2 hücrelik adımlarla ilerler. Yerleştirme aralığı en az 2 tik (hız 5), normal bir istemcinin tıklama hızını aşmaz.

Kaynak alanı ve açlık
 /doldur kaynakalan1, /doldur kaynakalan2 : bir bloğa bakarak tarama kutusunun iki köşesi (yükseklik de dahil)
 /doldur tara   : kutudaki tüm sandık, fıçı ve shulker'ları kaynak olarak ekler (başlarken de otomatik taranır)
 Boşalttığı kaynaklar işaretlenir ve bir daha açılmaz; kaynaklardan oyuncuya en yakın olana gider. /doldur tara işaretleri sıfırlar.
 /doldur ac N    : açlık N çubuğa (1 çubuk = 2 puan) inince yemek komutunu yazar, 0 kapatır (varsayılan 4)
 /doldur yemek feed : yazılacak komutu değiştirir (varsayılan feed)

Süre sınırı
 /doldur saat 5          : toplam 5 saat çalışınca durur ve bitiş komutunu yazar (0 = kapalı). Süre, durdurup başlatsan da birikir.
 /doldur sonkomut is go  : süre dolunca yazılacak komut (varsayılan is go)
 Süre dolunca ekran açıksa kapatır, durur, sonra komutu yazar.
