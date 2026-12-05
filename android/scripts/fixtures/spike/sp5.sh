# SP5 steps, run as the shell user by W1QaTest#sp5Changes. Touches only Pictures/TBSeed/SP5/.
dir=/sdcard/Pictures/TBSeed/SP5
src=/sdcard/Pictures/TBSeed/Distinct
scan() { content call --uri content://media --method scan_volume --arg external_primary >/dev/null; }
case "$1" in
  push3) mkdir -p $dir; for i in 1 2 3; do cp $src/distinct_city_$i.jpg $dir/sp5_new_$i.jpg; done; scan ;;
  favorite) content update --uri content://media/external/images/media/$2 --bind is_favorite:i:1 ;;
  rm) rm $dir/sp5_new_3.jpg; scan ;;
  burst10) for i in 0 1 2 3 4 5 6 7 8 9; do cp $src/distinct_city_1.jpg $dir/sp5_burst_$i.jpg; content call --uri content://media --method scan_file --arg $dir/sp5_burst_$i.jpg >/dev/null; done ;;
  burstfast) for i in 0 1 2 3 4 5 6 7 8 9; do cp $src/distinct_city_2.jpg $dir/sp5_fast_$i.jpg; done; scan ;;
  clean) rm -r $dir; scan ;;
esac
