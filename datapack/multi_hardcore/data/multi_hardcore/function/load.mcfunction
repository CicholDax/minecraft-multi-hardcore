scoreboard objectives add hc.deaths deathCount
scoreboard objectives add hc.state dummy
# add 0: 未設定なら0で初期化し、ゲームオーバー済みの状態は保持する
scoreboard players add #over hc.state 0
